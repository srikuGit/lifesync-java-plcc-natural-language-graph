package com.lifesync.poc.conversation;

import com.lifesync.poc.mcp.GraphMcpClient;
import com.lifesync.poc.product.*;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.*;

/** Bounded Java dispatcher: at most one goal-list and one search MCP tool call per turn. */
@Service
public class ConversationService {
    private final GraphMcpClient tools;
    private final ConversationPlanner planner;
    public ConversationService(GraphMcpClient tools,ConversationPlanner planner){this.tools=tools;this.planner=planner;}
    public ConversationState start(String customer){
        if(customer==null||!customer.matches("[A-Za-z0-9_-]{1,64}"))throw new IllegalArgumentException("Enter a valid customer ID.");
        var state = new ConversationState(tools.customerProfile(customer));
        loadGraph(state);
        return state;
    }
    private void loadGraph(ConversationState state) {
        state.goals = tools.customerGraph(state.profile().customerId(), null);
        state.retrievedAt = System.currentTimeMillis();
    }
    public void refreshProfile(ConversationState state){state.updateProfile(tools.customerProfile(state.profile().customerId()));}
    public ConversationState.Reply turn(ConversationState state,String question){return turn(state,question,null);}
    public ConversationState.Reply turn(ConversationState state,String question,String action){
        if(action!=null&&!Set.of("GOALS","MERCHANTS","OFFERS","CONSULTANTS").contains(action))throw new IllegalArgumentException("Unknown assistant action.");
        if(question==null||question.isBlank()||question.length()>500)throw new IllegalArgumentException("Enter a question of up to 500 characters.");
        if(!state.busy.compareAndSet(false,true))throw new IllegalStateException("Another reply is being prepared. Please wait.");
        int toolCalls=0;
        try {
            if(state.goals==null||System.currentTimeMillis()-state.retrievedAt>300_000){
                loadGraph(state);toolCalls++;
                state.lastResult=null;state.previous=null;
            }
            refreshProfile(state);toolCalls++;
            // Example buttons carry an explicit action, so shopping requests cannot be misclassified as lending.
            var plan=action==null?planner.plan(state,state.goals,question):new ConversationPlanner.Plan(action,
                state.goals.goals().stream().filter(g->action.equals("GOALS")
                    ||action.equals("CONSULTANTS")&&"HOME_PURCHASE".equals(g.productId())
                    ||!action.equals("CONSULTANTS")&&"PLCC".equals(g.productId()))
                    .map(CustomerSubgraph.Goal::goalId).toList(),false,null,null,"DISTANCE",action.equals("OFFERS"),null,"");
            if(plan.action().equals("HELP"))return save(state,question,new ConversationState.Reply(
                "I can list goals, find nearby PLCC shops, compare shopping discounts, or locate home-loan consultants for home-purchase goals. Try “View Goals”, “Show shops near me”, or “Find home-loan consultants”.","ASSISTANT_HELP",null,false,false,toolCalls));
            if(plan.action().equals("EXPLAIN")) {
                if(state.lastResult==null)return save(state,question,new ConversationState.Reply("Ask for shops or discounts first, then I can explain the displayed matches.","GRAPH",null,false,false,toolCalls));
                if(restricted(state.lastResult))return save(state,question,new ConversationState.Reply("PLCC merchant details are not displayed for this account.","ACCOUNT_RESTRICTED",state.lastResult,true,true,toolCalls));
                String text=plan.explanation();
                if(text.length()<10||text.matches("(?s).*[0-9<>$%].*")||text.toLowerCase(Locale.ROOT).matches(".*\\b(guaranteed|approved|approval|eligible)\\b.*"))
                    text="These merchants match the categories of the matching PLCC shopping goals. Compare the displayed locations, discounts and offer conditions.";
                return save(state,question,new ConversationState.Reply(text,"GRAPH_GROUNDED_EXPLANATION",state.lastResult,true,restricted(state.lastResult),toolCalls));
            }
            // A named goal starts a fresh search; model-selected limits must not silently hide shops.
            boolean namedGoal=state.goals.goals().stream().anyMatch(g->normalized(question).contains(normalized(g.description())));
            boolean reusePrevious=plan.reusePrevious()&&!namedGoal;
            var selected=new ArrayList<>(plan.goalIds());
            if(reusePrevious&&state.previous!=null&&selected.isEmpty()) {
                selected.addAll(state.previous.goalIds());
                if(!plan.action().equals("GOALS")) selected.removeIf(id->state.goals.goals().stream().anyMatch(g->
                    g.goalId().equals(id)&&!(plan.action().equals("CONSULTANTS")?"HOME_PURCHASE":"PLCC").equals(g.productId())));
            }
            Set<String> valid=new HashSet<>();state.goals.goals().forEach(g->valid.add(g.goalId()));
            if(!valid.containsAll(selected))throw new IllegalArgumentException("INVALID_PLAN");
            if(plan.action().equals("GOALS")){
                var selectedIds=Set.copyOf(selected);
                var goals=state.goals.goals().stream().filter(g->selectedIds.contains(g.goalId()))
                    .map(g->new CustomerSubgraph.Goal(g.goalId(),g.description(),g.productId(),g.productName(),g.categories(),g.status(),List.of())).toList();
                var homeGoalIds=goals.stream().filter(g->"HOME_PURCHASE".equals(g.productId()))
                    .map(CustomerSubgraph.Goal::goalId).toList();
                if(!homeGoalIds.isEmpty()) {
                    var referrals=tools.homeLoanConsultants(state.profile().customerId(),homeGoalIds,5);toolCalls++;
                    if(toolCalls>3)throw new IllegalStateException("Tool budget exceeded");
                    Map<String,CustomerSubgraph.Goal> byId=new HashMap<>();
                    for(var goal:referrals.goals()) {
                        if(!"HOME_PURCHASE".equals(goal.productId())||!homeGoalIds.contains(goal.goalId()))
                            throw new IllegalStateException("MCP scope mismatch");
                        byId.put(goal.goalId(),goal);
                    }
                    goals=goals.stream().map(goal->{
                        var referral=byId.get(goal.goalId());
                        return referral==null?goal:new CustomerSubgraph.Goal(goal.goalId(),goal.description(),
                            goal.productId(),goal.productName(),goal.categories(),referral.status(),
                            List.of(),referral.consultants());
                    }).toList();
                }
                var graph=new CustomerSubgraph(state.profile().customerId(),state.profile().displayName(),goals);
                state.previous=plan;state.lastResult=null;
                return save(state,question,new ConversationState.Reply(goals.isEmpty()?"No goals matched that request.":
                    "Here are the matching goals. Home-purchase goals include nearby consultant referrals; ask about shops or discounts for PLCC shopping goals.","MCP_GOALS",graph,false,false,toolCalls));
            }
            if(plan.action().equals("CONSULTANTS")) {
                List<String> homeGoals=state.goals.goals().stream().filter(g->"HOME_PURCHASE".equals(g.productId()))
                    .map(CustomerSubgraph.Goal::goalId).toList();
                if(selected.isEmpty())selected.addAll(homeGoals);
                if(selected.stream().anyMatch(id->state.goals.goals().stream().noneMatch(g->
                        g.goalId().equals(id)&&"HOME_PURCHASE".equals(g.productId()))))
                    return save(state,question,new ConversationState.Reply(
                        "Home-loan consultant referrals are available only for your home-purchase goals.","PRODUCT_POLICY",null,false,false,toolCalls));
                if(selected.isEmpty())return save(state,question,new ConversationState.Reply(
                    "There are no home-purchase goals to match with a home-loan consultant.","PRODUCT_POLICY",null,false,false,toolCalls));
                var found=tools.homeLoanConsultants(state.profile().customerId(),List.copyOf(selected),5);toolCalls++;
                if(toolCalls>3)throw new IllegalStateException("Tool budget exceeded");
                if(found.goals().stream().anyMatch(g->!"HOME_PURCHASE".equals(g.productId())||!selected.contains(g.goalId())))
                    throw new IllegalStateException("MCP scope mismatch");
                int count=found.goals().stream().mapToInt(g->g.consultants().size()).sum();
                state.lastResult=found;
                state.previous=new ConversationPlanner.Plan("CONSULTANTS",List.copyOf(selected),false,
                    null,null,"DISTANCE",null,5,"");
                boolean noLocation=found.goals().stream().anyMatch(g->"NO_CUSTOMER_LOCATION".equals(g.status()));
                String message=noLocation?"Your address has not been located yet. Nearby consultant results need a successful address lookup.":
                    count==0?"No located home-loan consultants were found for your home-purchase goals.":
                    "Here are the nearest home-loan consultants for your home-purchase goals. Compare their locations and banks; this is not a loan offer or recommendation.";
                return save(state,question,new ConversationState.Reply(message,"MCP_HOME_LOAN_CONSULTANTS",
                    found,true,false,toolCalls));
            }
            var selectedIds=Set.copyOf(selected);
            var plcc=state.goals.goals().stream().filter(g->"PLCC".equals(g.productId()))
                .filter(g->selectedIds.contains(g.goalId())).map(CustomerSubgraph.Goal::goalId).toList();
            if(plcc.isEmpty())return save(state,question,new ConversationState.Reply("I can show those goals, but merchant and offer details are available only for PLCC shopping goals.","PRODUCT_POLICY",null,false,false,toolCalls));
            // Reject non-PLCC selection, rather than accidentally broadening it to all PLCC goals.
            if(!selected.isEmpty()&&selected.stream().anyMatch(id->state.goals.goals().stream().anyMatch(g->g.goalId().equals(id)&&!"PLCC".equals(g.productId()))))
                return save(state,question,new ConversationState.Reply("I can list home lending and auto-loan goals, but cannot show merchants or offers for those products.","PRODUCT_POLICY",null,false,false,toolCalls));
            Double distance=plan.maxDistanceMiles(),discount=plan.minDiscountPercent();
            if(reusePrevious&&state.previous!=null){if(distance==null)distance=state.previous.maxDistanceMiles();if(discount==null)discount=state.previous.minDiscountPercent();}
            String sort=plan.sort()!=null?plan.sort():reusePrevious&&state.previous!=null&&state.previous.sort()!=null?state.previous.sort():"DISTANCE";
            boolean offersOnly=(plan.offersOnly()!=null?plan.offersOnly():reusePrevious&&state.previous!=null&&Boolean.TRUE.equals(state.previous.offersOnly()))||plan.action().equals("OFFERS");
            Integer requestedLimit=requestedShopLimit(question);
            int limit=requestedLimit!=null?requestedLimit:reusePrevious&&state.previous!=null&&state.previous.limit()!=null?state.previous.limit():5;
            Double toolDiscount=discount!=null?discount:offersOnly?0d:null;
            var found="DISCOUNT".equals(sort)
                ? tools.plccMerchants(state.profile().customerId(),plcc,distance,toolDiscount,5,true)
                : tools.plccMerchants(state.profile().customerId(),plcc,distance,toolDiscount,5);
            toolCalls++;
            if(toolCalls>3)throw new IllegalStateException("Tool budget exceeded");
            List<CustomerSubgraph.Goal> results=new ArrayList<>();
            for(var goal:found.goals()){
                if(!"PLCC".equals(goal.productId())||!plcc.contains(goal.goalId()))throw new IllegalStateException("MCP scope mismatch");
                var providers=goal.providers().stream().filter(p->!offersOnly||!p.offers().isEmpty())
                    .limit(limit).toList();
                results.add(new CustomerSubgraph.Goal(goal.goalId(),goal.description(),goal.productId(),goal.productName(),goal.categories(),goal.status(),providers));
            }
            var graph=new CustomerSubgraph(state.profile().customerId(),state.profile().displayName(),List.copyOf(results));
            state.lastResult=graph;state.previous=new ConversationPlanner.Plan(plan.action(),plcc,false,distance,discount,sort,offersOnly,limit,"");
            boolean restricted=restricted(graph);int count=graph.goals().stream().mapToInt(g->g.providers().size()).sum();
            String message=restricted?"I found matching PLCC shopping goals. Merchant details are not displayed for this account.":
                graph.goals().stream().anyMatch(g->"NO_CUSTOMER_LOCATION".equals(g.status()))?"Nearby shops require a mapped customer address. The address could not be located.":
                count==0?(distance!=null?"No eligible PLCC shops matched the requested distance and any other filters. Try a wider search.":
                    "No located PLCC merchants matched those filters. Try a wider distance or a lower minimum discount."):
                "Here are the matching PLCC shops"+(offersOnly?" with available offers":"")+". Distances are approximate straight-line miles; offer conditions still apply.";
            return save(state,question,new ConversationState.Reply(message,"MCP_PLCC_RESULTS",graph,true,restricted,toolCalls));
        } catch(Exception ex){
            String code="ASSISTANT_UNAVAILABLE";Throwable root=ex;
            for(int i=0;i<10&&root.getCause()!=null;i++)root=root.getCause();
            if(root instanceof TimeoutException)code="MODEL_TIMEOUT";
            else if ("MODEL_UNAVAILABLE".equals(ex.getMessage()) || ex instanceof ExecutionException) code="MODEL_UNAVAILABLE";
            else if(ex instanceof RejectedExecutionException)code="MODEL_BUSY";
            else if(ex instanceof IllegalArgumentException||ex instanceof com.fasterxml.jackson.core.JsonProcessingException)code="INVALID_PLAN";
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Conversation failed: {}",code);
            String message = switch (code) {
                case "MODEL_UNAVAILABLE" -> "Custom search requires Ollama. Check that Ollama is running with the configured model, then try again.";
                case "MODEL_TIMEOUT", "MODEL_BUSY" -> "Ollama could not finish this search. Please try again.";
                case "INVALID_PLAN" -> "The search could not be interpreted. Try rephrasing your question.";
                default -> "I couldn't complete that request. Please try again.";
            };
            return save(state,question,new ConversationState.Reply(message+" ["+code+"]","SEARCH_ERROR",null,false,false,toolCalls));
        } finally {state.busy.set(false);}
    }
    private static String normalized(String text){return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+"," ").strip();}
    private static Integer requestedShopLimit(String question){
        var match=java.util.regex.Pattern.compile("(?i)\\b(one|two|three|four|five|[1-5])\\s+(?:(?:nearest|closest|best|matching)\\s+)?(?:shops?|stores?|merchants?|providers?|results?)\\b").matcher(question);
        if(!match.find())return null;
        return switch(match.group(1).toLowerCase(Locale.ROOT)){
            case "one"->1;case "two"->2;case "three"->3;case "four"->4;case "five"->5;default->Integer.valueOf(match.group(1));};
    }
    private boolean restricted(CustomerSubgraph g){return g.goals().stream().anyMatch(goal->"PLCC_ACCOUNT_RESTRICTED".equals(goal.status()));}
    private ConversationState.Reply save(ConversationState s,String q,ConversationState.Reply reply){s.add(q,reply);return reply;}
}
