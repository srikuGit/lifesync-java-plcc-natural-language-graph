package com.lifesync.poc.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/** Synthetic ratings for the legacy merchant email demo. */
@Component
public class ShopRatingsCatalog {
    public record Rating(String merchantId, double rating, int reviewCount) {}
    private final ObjectMapper mapper;
    private final Path path;

    public ShopRatingsCatalog(ObjectMapper mapper,
            @Value("${lifesync.input-dir:./data/input}") String inputDir) {
        this.mapper=mapper;
        this.path=Path.of(inputDir,"shop-ratings.json");
    }

    public Map<String,Rating> snapshot() {
        try {
            Rating[] ratings=mapper.readValue(path.toFile(),Rating[].class);
            return Arrays.stream(ratings).filter(Objects::nonNull).filter(r->r.merchantId()!=null)
                .collect(Collectors.toUnmodifiableMap(Rating::merchantId,r->r,(first,ignored)->first));
        } catch(Exception ignored) {
            return Map.of();
        }
    }
}
