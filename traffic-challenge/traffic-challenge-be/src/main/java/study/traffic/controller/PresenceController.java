package study.traffic.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import study.traffic.model.Heartbeat;
import study.traffic.model.PresenceCount;
import study.traffic.service.PresenceService;

@Tag(name = "접속 현황", description = "탭별 접속 신호 갱신과 활성 사용자 집계")
@RestController
@RequestMapping("/api")
public class PresenceController {
    private final PresenceService presence;

    public PresenceController(PresenceService presence) {
        this.presence = presence;
    }

    @PostMapping("/presence/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "탭 접속 신호 갱신", description = "같은 사용자와 탭의 마지막 접속 시각 및 현재 상품을 갱신한다.")
    @ApiResponse(responseCode = "204", description = "갱신 완료", content = @Content)
    @ApiResponse(responseCode = "400", description = "필수 UUID 누락, 잘못된 입력 형식 또는 존재하지 않는 상품", content = @Content)
    public void heartbeat(@RequestBody Heartbeat heartbeat) {
        presence.heartbeat(heartbeat);
    }

    @GetMapping("/presence")
    @Operation(summary = "전체 접속 인원 조회",
        description = "최근 30초 이내에 신호를 보낸 사용자를 센다. 한 사용자가 여러 탭을 열어도 한 명으로 집계한다.")
    public PresenceCount presence() {
        return presence.countActiveUsers();
    }

    @GetMapping("/products/{id}/presence")
    @Operation(summary = "상품별 접속 인원 조회",
        description = "최근 30초 이내에 해당 상품에서 신호를 보낸 사용자를 중복 없이 센다.")
    @ApiResponse(responseCode = "200", description = "해당 상품의 활성 사용자 수", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "상품 번호 형식 오류", content = @Content)
    @ApiResponse(responseCode = "404", description = "등록되지 않은 상품 번호", content = @Content)
    public PresenceCount productPresence(@Parameter(description = "상품 번호", example = "1") @PathVariable long id) {
        return presence.countActiveUsersForProduct(id);
    }
}
