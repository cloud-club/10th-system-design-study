package study.traffic.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import study.traffic.controller.api.PresenceApi;
import study.traffic.domain.Heartbeat;
import study.traffic.domain.PresenceCount;
import study.traffic.service.PresenceService;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PresenceController implements PresenceApi {
    private final PresenceService presence;

    @PostMapping("/presence/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Override
    public void heartbeat(@RequestBody Heartbeat heartbeat) {
        presence.heartbeat(heartbeat);
    }

    @GetMapping("/presence")
    @Override
    public PresenceCount presence() {
        return presence.countActiveUsers();
    }

    @GetMapping("/products/{id}/presence")
    @Override
    public PresenceCount productPresence(@PathVariable long id) {
        return presence.countActiveUsersForProduct(id);
    }
}
