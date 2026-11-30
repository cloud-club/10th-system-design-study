package study.traffic.config;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.DateTimeSchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@OpenAPIDefinition(
	info =
	@Info(
		title = "트래픽 버티기 챌린지 · 상점 API",
		version = "1.0",
		description =
			"참가팀의 상품, 접속 인원, 주문 및 승인 거래액 API입니다. "
				+ "금액 단위는 원(KRW)입니다. 주문을 재시도할 때는 처음 사용한 주문 UUID를 유지하세요."))
public class OpenApiConfig {
	@Bean
	OpenApiCustomizer storeErrorResponses() {
		return api -> {
			// Spring Boot's default JSON error response, shared by all store endpoints.
			ObjectSchema error = new ObjectSchema();
			error.addProperty("timestamp", new DateTimeSchema());
			error.addProperty("status", new IntegerSchema().example(404));
			error.addProperty("error", new StringSchema().example("Not Found"));
			error.addProperty("path", new StringSchema().example("/api/products/999"));
			api.getComponents().addSchemas("StoreError", error);

			for (var path : api.getPaths().values()) {
				for (var operation : path.readOperations()) {
					documentClientErrors(operation);
				}
			}
		};
	}

	private static void documentClientErrors(Operation operation) {
		for (var entry : operation.getResponses().entrySet()) {
			if (!entry.getKey().startsWith("4")) {
				continue;
			}

			var schema = new Schema<>().$ref("#/components/schemas/StoreError");
			var json = new MediaType().schema(schema);
			entry.getValue().setContent(new Content().addMediaType("application/json", json));
		}
	}
}
