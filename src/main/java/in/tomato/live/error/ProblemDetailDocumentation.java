package in.tomato.live.error;

import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import java.util.List;

import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;

@Component
class ProblemDetailDocumentation implements OpenApiCustomizer {
    @Override
    public void customise(OpenAPI api) {
        // Otherwise springdoc infers the successful return type for every declared error.
        ModelConverters.getInstance().read(ProblemDetail.class).forEach(api.getComponents()::addSchemas);
        var problem = new MediaType().schema(new Schema<>().$ref("#/components/schemas/ProblemDetail"));
        for (String route : List.of("/api/auth/login", "/api/auth/register", "/api/orders",
                "/api/riders/{id}/location", "/api/eval/actors")) {
            var path = api.getPaths().get(route);
            if (path != null && path.getPost() != null) {
                path.getPost().getResponses().addApiResponse("429",
                        new ApiResponse().description("Rate limit exceeded. Retry-After gives seconds to wait"));
            }
        }
        api.getPaths().values().forEach(path -> path.readOperations().forEach(operation ->
                operation.getResponses().forEach((code, response) -> {
                    if (code.startsWith("4") || code.startsWith("5")) {
                        response.setContent(new Content().addMediaType(APPLICATION_PROBLEM_JSON_VALUE, problem));
                    }
                })));
    }
}
