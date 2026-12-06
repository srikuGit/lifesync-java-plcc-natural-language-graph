package com.lifesync.poc.product;

import com.lifesync.poc.graph.GraphRepository;
import org.neo4j.driver.*;
import org.springframework.stereotype.Repository;
import java.util.*;

/** Read-only application queries are predefined and always start at the requested customer. */
@Repository
public class ProductGraphRepository {
    private final Driver driver;
    private final GraphRepository customers;
    public ProductGraphRepository(Driver driver, GraphRepository customers) {
        this.driver = driver; this.customers = customers;
    }
    public record GoalFact(String id, String description, String product, String productName,
                           List<String> categories) {}
    public record CustomerOpportunityFact(String customerId, String customerName, String productId) {}
    public record ConsultantFact(String id, String name, String bankName, String phoneNumber, double rating,
                                 int reviewCount, String addressLine, String city, String state, String postalCode,
                                 double latitude, double longitude) {}
    public List<CustomerOpportunityFact> customerOpportunities() {
        try (Session session=driver.session()) {
            return session.executeRead(tx->tx.run("""
                MATCH (c:Customer)-[:HAS_GOAL]->(g:Goal)
                WHERE g.ecn=c.ecn AND coalesce(g.ownerCustomerId,c.customerId)=c.customerId
                WITH c,coalesce(g.productId,'PLCC') AS product
                WITH DISTINCT c,product
                WHERE product='HOME_PURCHASE'
                    OR (product='PLCC' AND c.plccAccountStatus='ACTIVE')
                RETURN c.customerId AS customerId,
                    trim(coalesce(c.firstName,c.name,'')+' '+coalesce(c.lastName,'')) AS customerName,
                    product AS productId
                ORDER BY customerId,productId
                """).list(r->new CustomerOpportunityFact(r.get("customerId").asString(),
                    r.get("customerName").asString(),r.get("productId").asString())));
        }
    }
    public List<GoalFact> goals(String customerId, String productId) {
        try (Session session = driver.session()) {
            return session.executeRead(tx -> tx.run("""
                MATCH (c:Customer {customerId:$customer})-[:HAS_GOAL]->(g:Goal)
                WHERE g.ecn=c.ecn AND coalesce(g.ownerCustomerId,c.customerId)=c.customerId
                WITH g, coalesce(g.productId,'PLCC') AS product
                WHERE $product = '' OR product = $product
                OPTIONAL MATCH (p:Product {productId:product})
                RETURN g.goalId AS id, g.description AS description, product,
                    coalesce(p.name,'Private label credit card') AS name,
                    coalesce(g.categories,[]) AS categories
                ORDER BY id LIMIT 201
                """, Map.of("customer", customerId, "product", productId)).list(r -> new GoalFact(
                    r.get("id").asString(), r.get("description").asString(), r.get("product").asString(),
                    r.get("name").asString(), r.get("categories").asList(Value::asString))));
        }
    }
    public List<GraphRepository.Candidate> candidates(String customerId, String goalId, String productId) {
        try (Session session = driver.session()) {
            return session.executeRead(tx -> tx.run("""
                MATCH (c:Customer {customerId:$customer})-[:HAS_GOAL]->(g:Goal {goalId:$goal})
                      -[:CLASSIFIED_AS]->(cat:Category)<-[:SUPPORTS_CATEGORY]-(p:Product {productId:$product})
                WHERE g.ecn=c.ecn AND coalesce(g.ownerCustomerId,c.customerId)=c.customerId
                    AND coalesce(g.productId,'PLCC') = p.productId
                    AND p.productId='PLCC' AND c.plccAccountStatus='ACTIVE'
                MATCH (m:Merchant {active:true})-[:OFFERS_CATEGORY]->(cat)
                MATCH (m)-[:HAS_STORE]->(s:Store)
                WHERE s.latitude IS NOT NULL AND s.longitude IS NOT NULL
                RETURN DISTINCT m.merchantId AS id,s.storeId AS store,m.name AS name,
                    cat.categoryId AS category,m.description AS description,
                    s.city AS city,s.state AS state,coalesce(s.matchedAddress,s.addressLine) AS address,
                    m.rating AS rating,m.reviewCount AS reviewCount,
                    s.latitude AS lat,s.longitude AS lon
                ORDER BY id,store,category
                """, Map.of("customer",customerId,"goal",goalId,"product",productId))
                .list(r -> new GraphRepository.Candidate(r.get("id").asString(),r.get("store").asString(),
                    r.get("name").asString(),r.get("category").asString(),r.get("description").asString(""),
                    r.get("city").asString(""),r.get("state").asString(""),r.get("address").asString(""),
                    r.get("lat").asDouble(),r.get("lon").asDouble(),
                    r.get("rating").isNull()?null:r.get("rating").asDouble(),
                    r.get("reviewCount").isNull()?null:r.get("reviewCount").asInt())));
        }
    }
    public List<ConsultantFact> homeLoanConsultants() {
        try (Session session = driver.session()) {
            return session.executeRead(tx -> tx.run("""
                MATCH (h:HomeLoanConsultant)
                WHERE h.geocodeStatus='RESOLVED' AND h.latitude IS NOT NULL AND h.longitude IS NOT NULL
                RETURN h.consultantId AS id,h.name AS name,h.bankName AS bank,h.phoneNumber AS phone,
                    h.rating AS rating,h.reviewCount AS reviewCount,
                    h.addressLine AS address,h.city AS city,h.state AS state,h.postalCode AS postal,
                    h.latitude AS lat,h.longitude AS lon
                ORDER BY id
                """).list(r -> new ConsultantFact(r.get("id").asString(),r.get("name").asString(),
                    r.get("bank").asString(),r.get("phone").asString(),r.get("rating").asDouble(),
                    r.get("reviewCount").asInt(),r.get("address").asString(),r.get("city").asString(),
                    r.get("state").asString(),r.get("postal").asString(),r.get("lat").asDouble(),r.get("lon").asDouble())));
        }
    }
    public Optional<CustomerProfile> profile(String customerId) {
        try (Session session=driver.session()) {
            return session.executeRead(tx -> tx.run("""
                MATCH (c:Customer {customerId:$customer})
                RETURN c.customerId AS id,coalesce(c.firstName,c.name,'') AS first,
                    coalesce(c.lastName,'') AS last,coalesce(c.city,'') AS city,
                    coalesce(c.state,'') AS state,coalesce(c.plccAccountStatus,'UNKNOWN') AS account
                """,Map.of("customer",customerId)).list(r -> new CustomerProfile(
                    r.get("id").asString(),r.get("first").asString(),r.get("last").asString(),
                    r.get("city").asString(),r.get("state").asString(),r.get("account").asString()))
                .stream().findFirst());
        }
    }
    public Optional<com.lifesync.poc.domain.Models.Customer> customer(String id) {
        return customers.customerById(id);
    }
}
