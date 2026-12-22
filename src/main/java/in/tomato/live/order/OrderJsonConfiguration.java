package in.tomato.live.order;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@Configuration
class OrderJsonConfiguration implements WebMvcConfigurer {
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        // Reject ambiguous or ignored input before computing the normalized request fingerprint.
        for (var converter : converters) {
            if (converter instanceof MappingJackson2HttpMessageConverter json) {
                var strict = json.getObjectMapper().copy()
                        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
                for (var type : List.of(CreateOrderRequest.class, OrderController.StatusRequest.class)) {
                    json.registerObjectMappersForType(type, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                }
            }
        }
    }
}
