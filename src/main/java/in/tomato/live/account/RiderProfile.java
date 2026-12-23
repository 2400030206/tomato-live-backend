package in.tomato.live.account;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "rider_profiles")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RiderProfile {
    @Id
    private UUID id;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "id")
    private UserAccount account;

    @Column(nullable = false)
    private int capacity;

    private Double latitude;
    private Double longitude;

    @Column(nullable = false)
    private boolean online;

    private Instant lastSeenAt;

    public RiderProfile(UserAccount account) {
        if (account.getRole() != Role.RIDER) {
            throw new IllegalArgumentException("Rider profile requires a rider");
        }
        this.account = account;
        this.capacity = 1;
    }

    public static RiderProfile onlineAt(UserAccount account, int capacity, double latitude, double longitude) {
        RiderProfile rider = new RiderProfile(account);
        rider.capacity = capacity;
        rider.latitude = latitude;
        rider.longitude = longitude;
        rider.online = true;
        rider.lastSeenAt = Instant.now();
        return rider;
    }
}
