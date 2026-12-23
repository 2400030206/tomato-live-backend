package in.tomato.live.account;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserAccount {
    @Id
    @GeneratedValue
    private UUID id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(unique = true, length = 254)
    private String email;

    @JsonIgnore
    @Column(length = 60)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Role role;

    private Double pickupLatitude;
    private Double pickupLongitude;

    public void setPickup(double latitude, double longitude) {
        if (role != Role.RESTAURANT) {
            throw new IllegalArgumentException("Only restaurants have a pickup point");
        }
        pickupLatitude = latitude;
        pickupLongitude = longitude;
    }

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public UserAccount(String name, String email, String passwordHash, Role role) {
        this.name = name;
        this.email = email;
        this.passwordHash = passwordHash;
        this.role = role;
    }

    // Evaluation actors have no login credentials and can only use the issued token.
    public static UserAccount evaluationActor(Role role) {
        if (role == Role.ADMIN) {
            throw new IllegalArgumentException("Evaluation cannot create administrators");
        }
        return new UserAccount("Evaluation " + role, null, null, role);
    }
}
