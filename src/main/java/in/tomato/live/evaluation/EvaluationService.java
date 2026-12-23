package in.tomato.live.evaluation;

import in.tomato.live.account.RiderProfile;
import in.tomato.live.account.RiderProfileRepository;
import in.tomato.live.account.Role;
import in.tomato.live.account.UserAccount;
import in.tomato.live.account.UserAccountRepository;
import in.tomato.live.rider.RiderLocationService;
import in.tomato.live.security.TokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class EvaluationService {
    private final UserAccountRepository accounts;
    private final RiderProfileRepository profiles;
    private final TokenService tokens;
    private final ApplicationEventPublisher events;

    @Transactional
    public ActorResponse createActors(ActorRequest request) {
        var riders = new ArrayList<ActorResponse.Rider>();
        var fixes = new ArrayList<RiderLocationService.Fix>();
        for (int i = 0; i < request.riders(); i++) {
            UserAccount account = accounts.save(UserAccount.evaluationActor(Role.RIDER));
            RiderProfile rider = profiles.save(RiderProfile.onlineAt(account, request.riderCapacity(),
                    request.near().lat(), request.near().lng()));
            riders.add(new ActorResponse.Rider(account.getId(), tokens.issue(account), rider.getCapacity()));
            fixes.add(new RiderLocationService.Fix(account.getId(), rider.getLatitude(), rider.getLongitude(),
                    rider.getLastSeenAt()));
        }
        events.publishEvent(new RiderLocationService.Updates(fixes));
        return new ActorResponse(riders, createActors(Role.RESTAURANT, request.restaurants(), request.near()),
                createActors(Role.CUSTOMER, request.customers(), null));
    }

    private List<ActorResponse.Actor> createActors(Role role, int count, ActorRequest.Location pickup) {
        var actors = new ArrayList<ActorResponse.Actor>();
        for (int i = 0; i < count; i++) {
            UserAccount account = UserAccount.evaluationActor(role);
            if (pickup != null) {
                account.setPickup(pickup.lat(), pickup.lng());
            }
            accounts.save(account);
            actors.add(new ActorResponse.Actor(account.getId(), tokens.issue(account)));
        }
        return actors;
    }
}
