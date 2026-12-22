package in.tomato.live.account;

import in.tomato.live.restaurant.RestaurantResponse;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserAccountRepository extends JpaRepository<UserAccount, UUID> {
    Optional<UserAccount> findByEmail(String email);
    boolean existsByIdAndRole(UUID id, Role role);
    List<RestaurantResponse> findByRole(Role role, Sort sort);
    List<RestaurantResponse> findByRoleAndNameContainingIgnoreCase(Role role, String name, Sort sort);
}
