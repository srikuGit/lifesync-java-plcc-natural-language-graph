package com.lifesync.poc.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.neo4j.driver.Driver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.*;

@Component
@Order(2)
public class HomeLoanConsultantIngestion implements ApplicationRunner {
    private final Driver driver;
    private final ObjectMapper mapper;
    private final Path input;

    public HomeLoanConsultantIngestion(Driver driver, ObjectMapper mapper,
            @Value("${lifesync.input-dir:./data/input}") String inputDir) {
        this.driver=driver;
        this.mapper=mapper;
        this.input=Path.of(inputDir);
    }

    @Override public void run(ApplicationArguments args) throws Exception {
        JsonNode source=mapper.readTree(input.resolve("homeLoanConsultant.json").toFile());
        if(!source.isArray()||source.isEmpty())throw new IllegalArgumentException("Home-loan consultant data must be a non-empty JSON array.");
        List<Map<String,Object>> rows=new ArrayList<>();
        Set<String> ids=new HashSet<>();
        for(JsonNode consultant:source) {
            String id=required(consultant,"id");
            if(!ids.add(id))throw new IllegalArgumentException("Duplicate home-loan consultant ID.");
            String phoneNumber=required(consultant,"phoneNumber");
            JsonNode address=consultant.path("address");
            String addressLine=required(address,"address_line_1");
            String city=required(address,"city");
            String state=required(address,"stateCode");
            String postalCode=required(address,"postalCode");
            double rating=rating(consultant);
            int reviewCount=reviewCount(consultant);
            rows.add(Map.ofEntries(Map.entry("id",id),Map.entry("name",required(consultant,"name")),
                Map.entry("bankName",required(consultant,"bankName")),Map.entry("phoneNumber",phoneNumber),
                Map.entry("rating",rating),Map.entry("reviewCount",reviewCount),Map.entry("addressLine",addressLine),
                Map.entry("city",city),Map.entry("state",state),Map.entry("postalCode",postalCode),
                Map.entry("address",String.join(", ",addressLine,city,state+" "+postalCode))));
        }
        try(var session=driver.session()) {
            session.run("CREATE CONSTRAINT home_loan_consultant_id IF NOT EXISTS "
                +"FOR (h:HomeLoanConsultant) REQUIRE h.consultantId IS UNIQUE").consume();
            session.executeWrite(tx->{
                tx.run("""
                    UNWIND $rows AS row
                    MERGE (h:HomeLoanConsultant {consultantId:row.id})
                    SET h.name=row.name,h.bankName=row.bankName,h.phoneNumber=row.phoneNumber,
                        h.rating=row.rating,h.reviewCount=row.reviewCount,h.addressLine=row.addressLine,
                        h.city=row.city,h.state=row.state,h.postalCode=row.postalCode,
                        h.address=row.address,h.latitude=null,h.longitude=null,h.geocodeStatus='PENDING'
                    """,Map.of("rows",rows)).consume();
                return null;
            });
        }
    }

    private static String required(JsonNode node,String field) {
        String value=node.path(field).asText("").strip();
        if(value.isEmpty())throw new IllegalArgumentException("Consultant record is missing "+field+".");
        return value;
    }

    private static double rating(JsonNode consultant) {
        JsonNode node=consultant.path("rating");
        double value=node.asDouble(Double.NaN);
        if(!node.isNumber()||!Double.isFinite(value)||value<0||value>5)
            throw new IllegalArgumentException("Consultant rating must be a number from 0 to 5.");
        return value;
    }

    private static int reviewCount(JsonNode consultant) {
        JsonNode node=consultant.path("reviewCount");
        if(!node.isIntegralNumber()||!node.canConvertToInt()||node.asInt()<1)
            throw new IllegalArgumentException("Consultant review count must be a positive integer.");
        return node.asInt();
    }
}
