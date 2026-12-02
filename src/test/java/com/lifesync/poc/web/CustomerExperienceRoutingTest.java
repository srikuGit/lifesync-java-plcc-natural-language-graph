package com.lifesync.poc.web;

import com.lifesync.poc.conversation.*;
import com.lifesync.poc.consent.PlccContactService;
import com.lifesync.poc.product.CustomerProfile;
import com.lifesync.poc.product.CustomerSubgraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.containsString;

class CustomerExperienceRoutingTest {
    @Test void renderedCustomerFormAndChatKeepDeploymentContextPath() throws Exception {
        var conversations=mock(ConversationService.class);
        var state=new ConversationState(new CustomerProfile("C001","Alex","Walker","Seattle","WA","ACTIVE"));
        when(conversations.start("C001")).thenReturn(state);
        var templates=new ClassLoaderTemplateResolver();
        templates.setPrefix("templates/");templates.setSuffix(".html");templates.setTemplateMode("HTML");
        var engine=new SpringTemplateEngine();engine.setTemplateResolver(templates);
        var views=new ThymeleafViewResolver();views.setTemplateEngine(engine);views.setCharacterEncoding("UTF-8");
        var mvc=MockMvcBuilders.standaloneSetup(new CustomerExperienceController(conversations,mock(PlccContactService.class)))
            .setViewResolvers(views).build();
        mvc.perform(get("/bank/").contextPath("/bank"))
            .andExpect(status().isOk()).andExpect(content().string(containsString("action=\"/bank/experience\"")));
        mvc.perform(get("/bank/experience").contextPath("/bank").param("customerId","C001").param("fresh","true"))
            .andExpect(status().isOk()).andExpect(content().string(containsString("Alex Walker")))
            .andExpect(content().string(containsString("data-chat-url=\"/bank/experience/chat\"")))
            .andExpect(content().string(containsString("data-reset-url=\"/bank/experience/reset\"")))
            .andExpect(content().string(containsString("src=\"/bank/js/experience.js?v=8\"")))
            .andExpect(content().string(containsString("href=\"/bank/experience?fresh=true&amp;customerId=C001\"")));
        var customerState=new ConversationState(state.profile());
        when(conversations.start("C001")).thenReturn(state,customerState);
        var graph=new CustomerSubgraph("C001","Alex Walker",List.of(
            new CustomerSubgraph.Goal("G1","Furnish the living room","PLCC","PLCC",List.of(),"MATCHED",List.of(
                new CustomerSubgraph.Provider("M1","S1","Example Shop","Seattle","WA",2,List.of(),"600 4th Ave, Seattle, WA 98104")))));
        when(conversations.turn(customerState,"Show shops near me")).thenAnswer(call -> {
            var reply=new ConversationState.Reply("Here are the matching shops.","MCP_PLCC_RESULTS",graph,true,false,0);
            customerState.add("Show shops near me",reply);
            return reply;
        });
        var session=new MockHttpSession();
        mvc.perform(get("/bank/experience").contextPath("/bank").session(session).param("customerId","C001"))
            .andExpect(content().string(containsString("Ask about this customer’s goals")));
        var page=mvc.perform(get("/bank/customer-agent").contextPath("/bank").session(session).param("customerId","C001"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("href=\"/bank/campaigns\"")))
            .andExpect(content().string(containsString("href=\"/bank/customer-agent\" aria-current=\"page\"")))
            .andExpect(content().string(containsString("Hi, Alex")))
            .andExpect(content().string(containsString("data-chat-url=\"/bank/customer-agent/chat\"")))
            .andExpect(content().string(containsString("data-action=\"CONSULTANTS\"")))
            .andExpect(content().string(containsString("Home-loan help")))
            .andReturn();
        var token=(String)page.getModelAndView().getModel().get("chatToken");
        var payload=new ObjectMapper().writeValueAsString(
            new CustomerExperienceController.Question("C001","Show shops near me",customerState.id(),token,null));
        mvc.perform(post("/bank/customer-agent/chat").contextPath("/bank").session(session)
            .contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Customer Agent")))
            .andExpect(content().string(containsString("Furnish the living room")))
            .andExpect(content().string(containsString("https://www.google.com/maps/dir/?api=1&amp;destination=600+4th+Ave%2C+Seattle%2C+WA+98104")));
        when(conversations.turn(customerState,"Show my goals")).thenAnswer(call -> {
            customerState.updateProfile(new CustomerProfile("C001","Alex","Walker","Seattle","WA","NONE"));
            var reply=new ConversationState.Reply("Here are the matching goals.","MCP_GOALS",null,false,false,0);
            customerState.add("Show my goals",reply);
            return reply;
        });
        var goalsPayload=new ObjectMapper().writeValueAsString(
            new CustomerExperienceController.Question("C001","Show my goals",customerState.id(),token,null));
        mvc.perform(post("/bank/customer-agent/chat").contextPath("/bank").session(session)
            .contentType(MediaType.APPLICATION_JSON).content(goalsPayload))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("data-assistant-history")))
            .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Example Shop"))))
            .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Google Maps directions"))));
        mvc.perform(post("/bank/experience/chat").contextPath("/bank").session(session)
            .contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isForbidden());
        mvc.perform(post("/bank/customer-agent/reset").contextPath("/bank").session(session)
            .contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isOk());
        verify(conversations,times(3)).start("C001");
    }
}
