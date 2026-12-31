package com.smartscraper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** One product result, as shown on a page. */
public class Product {

    private Long id;
    private String name;
    private BigDecimal price;
    private String currency;
    private String source;
    private String url;
    private String imageUrl;
    private String rating;
    private String reviews;
    private LocalDateTime createdAt;
    private String brand;
    private BigDecimal originalPrice;
    private String description;

    public Product() {
    }

    public Product(Long id, String name, BigDecimal price, String currency, String source, String url, String imageUrl) {
        this.id = id;
        this.name = name;
        this.price = price;
        this.currency = currency;
        this.source = source;
        this.url = url;
        this.imageUrl = imageUrl;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getImageUrl() {
        return imageUrl;
    }

    public void setImageUrl(String imageUrl) {
        this.imageUrl = imageUrl;
    }

    public String getRating() {
        return rating;
    }

    public void setRating(String rating) {
        this.rating = rating;
    }

    public String getReviews() {
        return reviews;
    }

    public void setReviews(String reviews) {
        this.reviews = reviews;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public String getBrand() {
        return brand;
    }

    public void setBrand(String brand) {
        this.brand = brand;
    }

    public BigDecimal getOriginalPrice() {
        return originalPrice;
    }

    public void setOriginalPrice(BigDecimal originalPrice) {
        this.originalPrice = originalPrice;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    /** Whole-percent saving against the original price, 0 when there is none. */
    public int getDiscount() {
        if (price == null || originalPrice == null || originalPrice.compareTo(price) <= 0) {
            return 0;
        }
        return originalPrice.subtract(price).multiply(BigDecimal.valueOf(100))
                .divide(originalPrice, 0, java.math.RoundingMode.HALF_UP).intValue();
    }
}
