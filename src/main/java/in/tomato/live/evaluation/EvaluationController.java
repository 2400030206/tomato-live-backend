package in.tomato.live.evaluation;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "tomato.evaluation-enabled", havingValue = "true")
@RequiredArgsConstructor
public class EvaluationController {
    private final EvaluationService evaluation;

    @PostMapping("/actors")
    public ActorResponse createActors(@Valid @RequestBody ActorRequest request) {
        return evaluation.createActors(request);
    }
}
