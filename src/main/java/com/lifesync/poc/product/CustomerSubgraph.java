package com.lifesync.poc.product;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Bounded, customer-scoped graph projection. No account identifiers or exact coordinates. */
public record CustomerSubgraph(String customerId, String displayName, List<Goal> goals) {
    public record Goal(String goalId, String description, String productId, String productName,
                       List<String> categories, String status, List<Provider> providers,
                       List<Consultant> consultants) {
        public Goal(String goalId, String description, String productId, String productName,
                    List<String> categories, String status, List<Provider> providers) {
            this(goalId, description, productId, productName, categories, status, providers, List.of());
        }
    }
    public record Provider(String merchantId, String storeId, String name, String city, String state,
                           double distanceMiles, List<ProductOfferCatalog.Offer> offers, String storeAddress,
                           Double rating, Integer reviewCount) {
        public Provider(String merchantId, String storeId, String name, String city, String state,
                        double distanceMiles, List<ProductOfferCatalog.Offer> offers) {
            this(merchantId, storeId, name, city, state, distanceMiles, offers, null, null, null);
        }

        public Provider(String merchantId, String storeId, String name, String city, String state,
                        double distanceMiles, List<ProductOfferCatalog.Offer> offers, String storeAddress) {
            this(merchantId, storeId, name, city, state, distanceMiles, offers, storeAddress, null, null);
        }

        public String directionsUrl() {
            if (storeAddress == null || storeAddress.isBlank()) return null;
            String address = storeAddress.strip();
            String destination = address.contains(",") ? address : Stream.of(address, city, state)
                .filter(Objects::nonNull).map(String::strip).filter(part -> !part.isEmpty())
                .collect(Collectors.joining(", "));
            return "https://www.google.com/maps/dir/?api=1&destination="
                + URLEncoder.encode(destination, StandardCharsets.UTF_8);
        }

        public String distanceLabel() {
            if (distanceMiles < 0.000001) return "Same mapped location";
            if (distanceMiles < 0.1) return "<0.1 mi";
            return String.format(java.util.Locale.ROOT,"%.1f mi",distanceMiles);
        }

        public boolean hasPersonalizedOffer() {
            return offers.stream().anyMatch(offer -> offer.customerId() != null);
        }

        public String ratingStars() {
            if (rating == null) return "";
            int stars=(int)Math.round(rating);
            return "★".repeat(stars)+"☆".repeat(5-stars);
        }

        public String ratingDescription() {
            return rating == null || reviewCount == null ? "" : String.format(java.util.Locale.ROOT,
                "%.1f out of 5 stars, %d illustrative reviews",rating,reviewCount);
        }
    }
    public record Consultant(String id, String name, String bankName, String phoneNumber, double rating,
                             int reviewCount, String addressLine, String city, String state, String postalCode,
                             double distanceMiles) {
        public String ratingStars() {
            int stars=(int)Math.round(rating);
            return "★".repeat(stars)+"☆".repeat(5-stars);
        }

        public String ratingDescription() {
            return String.format(java.util.Locale.ROOT,"%.1f out of 5 stars, %d reviews",rating,reviewCount);
        }

        public String distanceLabel() {
            if (distanceMiles < 0.000001) return "Same mapped location";
            if (distanceMiles < 0.1) return "<0.1 mi";
            return String.format(java.util.Locale.ROOT,"%.1f mi",distanceMiles);
        }
    }
}
