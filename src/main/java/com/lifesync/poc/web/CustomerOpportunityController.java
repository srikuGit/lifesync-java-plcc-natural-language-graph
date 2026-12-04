package com.lifesync.poc.web;

import com.lifesync.poc.product.CustomerSubgraph;
import com.lifesync.poc.product.CustomerSubgraphService;
import com.lifesync.poc.product.ProductGraphRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.List;
import java.util.NoSuchElementException;

@Controller
public class CustomerOpportunityController {
    public record Opportunity(String customerId,String customerName,String productId,String label) {}
    public record OfferDetails(String title,String terms,String merchantName,String city,String state,
                              String distanceLabel) {}
    public record OpportunityDetails(String title,String emptyMessage,List<OfferDetails> offers,
                                     List<CustomerSubgraph.Consultant> consultants) {}

    private final ProductGraphRepository graph;
    private final CustomerSubgraphService subgraphs;

    public CustomerOpportunityController(ProductGraphRepository graph,CustomerSubgraphService subgraphs) {
        this.graph=graph;
        this.subgraphs=subgraphs;
    }

    @GetMapping("/opportunities")
    public String opportunities(Model model) {
        model.addAttribute("opportunities",graph.customerOpportunities().stream()
            .map(fact->new Opportunity(fact.customerId(),fact.customerName(),fact.productId(),
                label(fact.productId()))).toList());
        return "customer-opportunities";
    }

    @GetMapping("/opportunities/{customerId}/{productId}")
    public String details(@PathVariable String customerId,@PathVariable String productId,Model model) {
        if(customerId==null||!customerId.matches("[A-Za-z0-9_-]{1,64}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid customer ID.");
        OpportunityDetails details;
        try {
            details=switch(productId) {
                case "PLCC" -> plccDetails(customerId);
                case "HOME_PURCHASE" -> homePurchaseDetails(customerId);
                default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Opportunity not found.");
            };
        } catch(NoSuchElementException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Customer not found.");
        }
        model.addAttribute("details",details);
        return "fragments/customer-opportunities :: details";
    }

    private OpportunityDetails plccDetails(String customerId) {
        CustomerSubgraph result=subgraphs.findPlccMerchants(customerId,List.of(),null,null,5);
        List<OfferDetails> offers=result.goals().stream().flatMap(goal->goal.providers().stream()
            .flatMap(provider->provider.offers().stream().map(offer->new OfferDetails(
                offer.title(),offer.terms(),provider.name(),provider.city(),provider.state(),
                provider.distanceLabel())))).toList();
        return new OpportunityDetails("Available PLCC offers",
            offers.isEmpty()?"There are no current eligible offers for this customer.":"",
            offers,List.of());
    }

    private OpportunityDetails homePurchaseDetails(String customerId) {
        CustomerSubgraph result=subgraphs.findHomeLoanConsultants(customerId,List.of(),5);
        List<CustomerSubgraph.Consultant> consultants=result.goals().stream()
            .flatMap(goal->goal.consultants().stream()).distinct().toList();
        String message=consultants.isEmpty()
            ?result.goals().stream().anyMatch(goal->"NO_CUSTOMER_LOCATION".equals(goal.status()))
                ?"A customer location is not available, so nearby consultants cannot be displayed."
                :"No located home-loan consultants are currently available."
            :"";
        return new OpportunityDetails("Home-loan consultants",message,List.of(),consultants);
    }

    private static String label(String productId) {
        return switch(productId) {
            case "PLCC" -> "PLCC offers";
            case "HOME_PURCHASE" -> "Home-loan support";
            default -> throw new IllegalArgumentException("Unsupported customer opportunity.");
        };
    }
}
