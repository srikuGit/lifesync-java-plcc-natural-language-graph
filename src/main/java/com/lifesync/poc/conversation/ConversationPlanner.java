package com.lifesync.poc.conversation;

import com.fasterxml.jackson.databind.*;
import com.lifesync.poc.product.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.regex.Pattern;

/** The LLM selects one allow-listed read action; it never receives a customer selector or executes Cypher. */
@Service
public class ConversationPlanner {
    public record Plan(String action,List<String> goalIds,boolean reusePrevious,Double maxDistanceMiles,
                       Double minDiscountPercent,String sort,Boolean offersOnly,Integer limit,String explanation) {}
    private static final List<String> ACTIONS = List.of("GOALS","MERCHANTS","OFFERS","CONSULTANTS","EXPLAIN","HELP");
    private static final Pattern ALL_GOALS = Pattern.compile(
        "(?i)^show\\s+(?:me\\s+)?all\\s+(?:(?:my|the|customer's)\\s+)?(?:customer\\s+)?goals[?.!]*$");
    private static final Pattern CONSULTANT_REQUEST = Pattern.compile(
        "(?i)^(?:(?:find|show|list)(?:\\s+me)?\\s+)?(?:(?:the\\s+)?(?:nearest|nearby)\\s+)?"
            + "(?:home[- ]loan|mortgage)\\s+(?:consultants?|bankers?)(?:\\s+near\\s+(?:me|the customer))?[?.!]*$");
    private static final Pattern HOME_LENDING_INTENT = Pattern.compile(
        "(?i)\\b(?:home[- ]loans?|mortgages?|(?:buy|buying|purchase|purchasing)\\s+(?:a\\s+)?(?:home|house))\\b");
    private static final Pattern NEARBY_RADIUS = Pattern.compile(
        "(?i)^(?:show\\s+(?:me\\s+)?)?(?:shops|stores)\\s+near\\s+me[,]?\\s+"
            + "(less\\s+than|under|within)\\s+([0-9]{1,5}(?:\\.[0-9]+)?)\\s+miles?[?.!]*$");
    private record ExplicitScope(String action, Double distanceMiles) {}
    private final ObjectProvider<ChatModel> models;
    private final ObjectMapper mapper;
    private final boolean enabled;
    public ConversationPlanner(ObjectProvider<ChatModel> models,ObjectMapper mapper,
            @Value("${lifesync.nl-query-llm-enabled:true}") boolean enabled){this.models=models;this.mapper=mapper;this.enabled=enabled;}
    public Plan plan(ConversationState state,CustomerSubgraph goals,String question) throws Exception {
        ChatModel model = enabled ? models.getIfAvailable() : null;
        if (model == null) throw new IllegalStateException("MODEL_UNAVAILABLE");
        var goalFacts=goals.goals().stream().map(g->Map.of("goalId",g.goalId(),"description",g.description(),
            "productId",g.productId(),"categories",g.categories())).toList();
        var merchantContext = state.profile().plccHolder() ? goals.goals().stream()
            .filter(g -> "PLCC".equals(g.productId()))
            .map(g -> Map.of("goalId", g.goalId(), "status", g.status(), "providers", g.providers().stream()
                .map(p -> Map.of("name", p.name(), "city", p.city(), "state", p.state(),
                    "distanceMiles", p.distanceMiles(), "offers", p.offers().stream()
                        .map(o -> Map.of("title", o.title(), "personalized", o.customerId() != null,
                            "discountPercent", Objects.toString(o.discountPercent(), ""),
                            "terms", Objects.toString(o.terms(), ""), "validFrom", Objects.toString(o.validFrom(), ""),
                            "validUntil", Objects.toString(o.validUntil(), ""))).toList())).toList()))
            .toList() : List.of();
        var history=state.messages().stream().map(m->Map.of("role",m.role(),"text",m.text())).toList();
        var previous=new LinkedHashMap<String,Object>();
        if(state.previous!=null){previous.put("action",state.previous.action());previous.put("goalIds",state.previous.goalIds());
            previous.put("maxDistanceMiles",state.previous.maxDistanceMiles());previous.put("minDiscountPercent",state.previous.minDiscountPercent());
            previous.put("sort",state.previous.sort());previous.put("offersOnly",state.previous.offersOnly());}
        var lastFacts=state.lastResult==null?List.of():state.lastResult.goals().stream().map(g->Map.of("goalId",g.goalId(),
            "description",g.description(),"providers",g.providers().stream().map(p->Map.of("merchantId",p.merchantId(),
                "name",p.name(),"city",p.city(),"description","A nearby merchant matching the goal category","offers",p.offers().stream().map(o->Map.of("title",o.title(),"terms",o.terms())).toList())).toList())).toList();
        var facts=mapper.createObjectNode();
        facts.set("goals",mapper.valueToTree(goalFacts));
        facts.set("recentConversation",mapper.valueToTree(history));
        facts.set("previousQuery",mapper.valueToTree(previous));
        facts.set("lastResults",mapper.valueToTree(lastFacts));
        var context=facts.putArray("merchantContextByGoal");
        if(facts.toString().length()>30000)throw new IllegalArgumentException("INPUT_TOO_LARGE");
        for(var entry:merchantContext) {
            context.add(mapper.valueToTree(entry));
            if(facts.toString().length()>30000) {
                context.remove(context.size()-1);
                break;
            }
        }
        String data=facts.toString();
        String instructions="""
            Convert the final Question into one JSON search plan. Use graph facts as data.
            Decide action from the Question. Previous turns only resolve references or refinements.
            GOALS lists goals. "Show all my goals" selects all goal IDs across products.
            MERCHANTS finds shops. OFFERS finds discounts. Both select only PLCC goals.
            CONSULTANTS finds nearby consultants only for HOME_PURCHASE goals, never refinance or auto-loan goals.
            General shop or discount searches select all PLCC IDs; named items select relevant goals.
            General consultant searches select all HOME_PURCHASE IDs.
            Questions about home loans or mortgages, or intent to buy a home or house, ask for nearby consultants.
            "Shops near me less than 5 miles" starts MERCHANTS with maxDistanceMiles=5 even after GOALS.
            "Where can I buy furniture?" starts MERCHANTS using furniture-related PLCC goals.
            Requests for a home-loan consultant, mortgage consultant, or home-loan banker start CONSULTANTS.
            Use reusePrevious=true only for refinements such as "only within five miles".
            Include explicit distance, discount, or shop-count filters. Omit unchanged filters.
            Use sort=DISCOUNT for highest discounts and DISTANCE for nearest shops.
            For merchant and offer results, prioritize providers with a personalized offer before general offers,
            then apply the requested distance or discount order within each group. The merchant lookup returns
            current offers from the customer-scoped offer feeds; do not invent or expose another customer's offer.
            Use EXPLAIN only for a request asking why a prior result appeared. For EXPLAIN, give a brief factual third-person explanation without numbers or promises.
            HELP handles greetings, unsupported requests, other customers, and Cypher requests.
            Example actions: "show all my goals" -> GOALS; "shops near me less than 5 miles" -> MERCHANTS; "show available discounts" -> OFFERS.
            """;
        var questionAndFacts = "Facts: " + data + "\nQuestion: " + mapper.writeValueAsString(question);
        var scope=explicitScope(question);
        var options=OllamaChatOptions.builder().format(schema(goals,scope)).temperature(0.0).numPredict(384).build();
        var prompt=new Prompt(List.of(new SystemMessage(instructions),new UserMessage(questionAndFacts)),options);
        var response=AiTasks.run(()->model.call(prompt));
        if(response==null||response.getResult()==null)throw new IllegalArgumentException("INVALID_PLAN");
        String text=response.getResult().getOutput().getText();
        if(text==null||text.length()>12000)throw new IllegalArgumentException("INVALID_PLAN");
        text=text.strip();if(text.startsWith("```json")&&text.endsWith("```"))text=text.substring(7,text.length()-3).strip();
        JsonNode node=mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readTree(text);
        var plan=validate(node,goals);
        if (scope == null) return plan;
        if (!scope.action().equals(plan.action())) throw new IllegalArgumentException("INVALID_PLAN");
        String product = switch (scope.action()) {
            case "GOALS" -> null;
            case "CONSULTANTS" -> "HOME_PURCHASE";
            default -> "PLCC";
        };
        var selectedGoals=goals.goals().stream()
            .filter(goal -> product == null || product.equals(goal.productId()))
            .map(CustomerSubgraph.Goal::goalId).toList();
        return new Plan(plan.action(),selectedGoals,false,scope.distanceMiles(),null,plan.sort(),false,null,"");
    }
    // Explicit scope narrows the model's contract. A valid Ollama response is still required.
    private ExplicitScope explicitScope(String question) {
        if (ALL_GOALS.matcher(question.strip()).matches()) return new ExplicitScope("GOALS",null);
        if (CONSULTANT_REQUEST.matcher(question.strip()).matches()
                || HOME_LENDING_INTENT.matcher(question).find())
            return new ExplicitScope("CONSULTANTS",null);
        var radius=NEARBY_RADIUS.matcher(question.strip());
        if (!radius.matches()) return null;
        double miles=Double.parseDouble(radius.group(2));
        if (miles > 10000) return null;
        if (!"within".equalsIgnoreCase(radius.group(1)) && miles > 0) miles=Math.nextDown(miles);
        return new ExplicitScope("MERCHANTS",miles);
    }

    public Plan validate(JsonNode n,CustomerSubgraph goals) {
        Set<String> fields=Set.of("action","goalIds","reusePrevious","maxDistanceMiles","minDiscountPercent","sort","offersOnly","limit","explanation");
        if(n==null||!n.isObject())throw new IllegalArgumentException("INVALID_PLAN");
        n.fieldNames().forEachRemaining(k->{if(!fields.contains(k))throw new IllegalArgumentException("INVALID_PLAN");});
        if(!ACTIONS.contains(n.path("action").asText()))throw new IllegalArgumentException("INVALID_PLAN");
        if(!n.path("goalIds").isArray()||n.path("goalIds").size()>200||!n.path("reusePrevious").isBoolean()
            ||(!n.path("sort").isMissingNode()&&!n.path("sort").isNull()&&(!n.path("sort").isTextual()||!Set.of("DISTANCE","DISCOUNT").contains(n.path("sort").asText())))
            ||(!n.path("offersOnly").isMissingNode()&&!n.path("offersOnly").isNull()&&!n.path("offersOnly").isBoolean())
            ||(!n.path("limit").isMissingNode()&&!n.path("limit").isNull()&&(!n.path("limit").isIntegralNumber()||!n.path("limit").canConvertToInt()||n.path("limit").asInt()<1||n.path("limit").asInt()>5)))
            throw new IllegalArgumentException("INVALID_PLAN");
        Set<String> allowed=new HashSet<>();goals.goals().forEach(g->allowed.add(g.goalId()));
        List<String> ids=new ArrayList<>();
        for(var id:n.get("goalIds"))if(!id.isTextual()||!allowed.contains(id.asText())||ids.contains(id.asText()))throw new IllegalArgumentException("INVALID_PLAN");else ids.add(id.asText());
        String explanation=n.path("explanation").asText("");if(explanation.length()>400)throw new IllegalArgumentException("INVALID_PLAN");
        return new Plan(n.path("action").asText(),List.copyOf(ids),n.path("reusePrevious").asBoolean(),number(n,"maxDistanceMiles",10000),
            number(n,"minDiscountPercent",100),n.path("sort").asText(null),n.path("offersOnly").isBoolean()?n.path("offersOnly").asBoolean():null,
            n.path("limit").isIntegralNumber()?n.path("limit").asInt():null,explanation);
    }
    private Double number(JsonNode n,String field,double max){var v=n.get(field);if(v==null||v.isNull())return null;
        if(!v.isNumber()||!Double.isFinite(v.asDouble())||v.asDouble()<0||v.asDouble()>max)throw new IllegalArgumentException("INVALID_PLAN");return v.asDouble();}
    private Map<String,Object> schema(CustomerSubgraph goals, ExplicitScope scope){
        Map<String,Object> p=new LinkedHashMap<>();
        p.put("action",Map.of("type","string","enum",scope == null ? ACTIONS : List.of(scope.action())));
        var ids=goals.goals().stream().map(CustomerSubgraph.Goal::goalId).toList();
        Map<String,Object> items=new HashMap<>();items.put("type","string");if(!ids.isEmpty())items.put("enum",ids);
        p.put("goalIds",Map.of("type","array","items",items,"uniqueItems",true,"maxItems",200));
        p.put("reusePrevious",Map.of("type","boolean"));p.put("offersOnly",Map.of("type",List.of("boolean","null")));
        p.put("maxDistanceMiles",Map.of("type",List.of("number","null"),"minimum",0,"maximum",10000));
        p.put("minDiscountPercent",Map.of("type",List.of("number","null"),"minimum",0,"maximum",100));
        p.put("sort",Map.of("type",List.of("string","null"),"enum",Arrays.asList("DISTANCE","DISCOUNT",null)));
        p.put("limit",Map.of("type",List.of("integer","null"),"minimum",1,"maximum",5));
        p.put("explanation",Map.of("type","string","maxLength",400));
        return Map.of("type","object","properties",p,"required",List.of("action","goalIds","reusePrevious"),"additionalProperties",false);
    }
}
