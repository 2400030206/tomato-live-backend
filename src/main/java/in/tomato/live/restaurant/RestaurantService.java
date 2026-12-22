package in.tomato.live.restaurant;

import in.tomato.live.account.Role;
import in.tomato.live.account.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RestaurantService {
    private static final Sort BY_NAME = Sort.by(Sort.Order.asc("name").ignoreCase(), Sort.Order.asc("id"));

    private final UserAccountRepository accounts;

    public List<RestaurantResponse> listAll() {
        return accounts.findByRole(Role.RESTAURANT, BY_NAME);
    }

    public List<RestaurantResponse> searchByName(String name) {
        String query = name.strip();
        if (query.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Restaurant name must not be blank");
        }
        return accounts.findByRoleAndNameContainingIgnoreCase(Role.RESTAURANT, query, BY_NAME);
    }
}
