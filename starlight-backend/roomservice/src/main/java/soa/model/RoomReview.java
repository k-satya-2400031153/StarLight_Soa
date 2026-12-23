package soa.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDateTime;

@Entity
@Table(name = "room_reviews")
public class RoomReview {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull(message = "roomId is required")
    private Long roomId;

    private String username;

    @Min(value = 1, message = "Rating must be between 1 and 5")
    @Max(value = 5, message = "Rating must be between 1 and 5")
    private int rating;

    @NotBlank(message = "Review title is required")
    private String title;

    @NotBlank(message = "Review comment is required")
    @Column(length = 1000)
    private String comment;

    private boolean verifiedStay;
    private LocalDateTime createdAt;

    // Async ONNX DistilBERT aspect enrichment fields (null until enriched or when ml-service is offline)
    private Double cleanlinessScore;
    private Double serviceScore;
    private Double locationScore;
    private Double valueScore;
    private Boolean spamFlag;
    private Double spamProbability;
    private Boolean mlEnriched;

    public RoomReview() {}

    public RoomReview(Long roomId, String username, int rating, String title, String comment, boolean verifiedStay) {
        this.roomId = roomId;
        this.username = username;
        this.rating = rating;
        this.title = title;
        this.comment = comment;
        this.verifiedStay = verifiedStay;
    }

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = LocalDateTime.now();
        }
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getRoomId() { return roomId; }
    public void setRoomId(Long roomId) { this.roomId = roomId; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public int getRating() { return rating; }
    public void setRating(int rating) { this.rating = rating; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public boolean isVerifiedStay() { return verifiedStay; }
    public void setVerifiedStay(boolean verifiedStay) { this.verifiedStay = verifiedStay; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public Double getCleanlinessScore() { return cleanlinessScore; }
    public void setCleanlinessScore(Double cleanlinessScore) { this.cleanlinessScore = cleanlinessScore; }

    public Double getServiceScore() { return serviceScore; }
    public void setServiceScore(Double serviceScore) { this.serviceScore = serviceScore; }

    public Double getLocationScore() { return locationScore; }
    public void setLocationScore(Double locationScore) { this.locationScore = locationScore; }

    public Double getValueScore() { return valueScore; }
    public void setValueScore(Double valueScore) { this.valueScore = valueScore; }

    public Boolean getSpamFlag() { return spamFlag; }
    public void setSpamFlag(Boolean spamFlag) { this.spamFlag = spamFlag; }

    public Double getSpamProbability() { return spamProbability; }
    public void setSpamProbability(Double spamProbability) { this.spamProbability = spamProbability; }

    public Boolean getMlEnriched() { return mlEnriched; }
    public void setMlEnriched(Boolean mlEnriched) { this.mlEnriched = mlEnriched; }
}
