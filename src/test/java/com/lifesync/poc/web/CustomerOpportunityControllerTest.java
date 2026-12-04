package com.lifesync.poc.web;

import com.lifesync.poc.product.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import java.time.LocalDate;
import java.util.List;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CustomerOpportunityControllerTest {
    private final ProductGraphRepository graph=mock(ProductGraphRepository.class);
    private final CustomerSubgraphService subgraphs=mock(CustomerSubgraphService.class);
    private MockMvc mvc;

    @BeforeEach void setup() {
        var resolver=new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode("HTML");
        resolver.setCharacterEncoding("UTF-8");
        var engine=new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        var views=new ThymeleafViewResolver();
        views.setTemplateEngine(engine);
        mvc=MockMvcBuilders.standaloneSetup(new CustomerOpportunityController(graph,subgraphs))
            .setViewResolvers(views).build();
    }

    @Test void dashboardShowsCustomerProductRowsWithoutInternalGoalDetails() throws Exception {
        when(graph.customerOpportunities()).thenReturn(List.of(
            new ProductGraphRepository.CustomerOpportunityFact("C001","Alex Walker","PLCC"),
            new ProductGraphRepository.CustomerOpportunityFact("C001","Alex Walker","HOME_PURCHASE")));

        mvc.perform(get("/opportunities"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Customer Opportunities")))
            .andExpect(content().string(containsString("Alex Walker")))
            .andExpect(content().string(containsString("PLCC offers")))
            .andExpect(content().string(containsString("Home-loan support")))
            .andExpect(content().string(containsString("Filter by customer ID")))
            .andExpect(content().string(containsString("Filter by customer name")))
            .andExpect(content().string(containsString("data-column-filter=\"0\"")))
            .andExpect(content().string(containsString("data-column-filter=\"1\"")))
            .andExpect(content().string(containsString("data-details-url=\"/opportunities/C001/PLCC\"")))
            .andExpect(content().string(not(containsString("goalId"))))
            .andExpect(content().string(not(containsString("HOME_PURCHASE</td>"))));
    }

    @Test void plccModalShowsCurrentEligibleOfferDetails() throws Exception {
        var offer=new ProductOfferCatalog.Offer("O1","PLCC","M1",null,"Sample offer","Illustrative terms",
            "ACTIVE",LocalDate.now().minusDays(1),LocalDate.now().plusDays(1),10d,null,null,null);
        var provider=new CustomerSubgraph.Provider("M1","S1","Local store","Seattle","WA",2d,List.of(offer));
        var goal=new CustomerSubgraph.Goal("G1","Internal goal text","PLCC","PLCC",
            List.of("HOME_FURNISHINGS"),"MATCHED",List.of(provider));
        when(subgraphs.findPlccMerchants("C001",List.of(),null,null,5))
            .thenReturn(new CustomerSubgraph("C001","Alex Walker",List.of(goal)));

        mvc.perform(get("/opportunities/C001/PLCC"))
            .andExpect(status().isOk())
            .andExpect(view().name("fragments/customer-opportunities :: details"))
            .andExpect(content().string(containsString("Available PLCC offers")))
            .andExpect(content().string(containsString("Sample offer")))
            .andExpect(content().string(not(containsString("Internal goal text"))));
        verify(subgraphs).findPlccMerchants("C001",List.of(),null,null,5);
    }

    @Test void homePurchaseModalShowsConsultantDetailsWithoutGoalDescription() throws Exception {
        var consultant=new CustomerSubgraph.Consultant("H1","Nearby consultant","Bank","206-555-0101",
            4.8,94,"1 Main St","Seattle","WA","98104",2d);
        var goal=new CustomerSubgraph.Goal("G1","Internal goal text","HOME_PURCHASE","Home purchase",
            List.of("HOME_PURCHASE"),"MATCHED",List.of(),List.of(consultant));
        when(subgraphs.findHomeLoanConsultants("C001",List.of(),5))
            .thenReturn(new CustomerSubgraph("C001","Alex Walker",List.of(goal)));

        mvc.perform(get("/opportunities/C001/HOME_PURCHASE"))
            .andExpect(status().isOk())
            .andExpect(view().name("fragments/customer-opportunities :: details"))
            .andExpect(content().string(containsString("Home-loan consultants")))
            .andExpect(content().string(containsString("Nearby consultant")))
            .andExpect(content().string(containsString("4.8 out of 5 stars, 94 reviews")))
            .andExpect(content().string(not(containsString("Internal goal text"))));
        verify(subgraphs).findHomeLoanConsultants("C001",List.of(),5);
    }

    @Test void unsupportedProductsAreNotExposedByDetailsEndpoint() throws Exception {
        mvc.perform(get("/opportunities/C001/AUTO_LOAN"))
            .andExpect(status().isNotFound());
        verifyNoInteractions(subgraphs);
    }
}
