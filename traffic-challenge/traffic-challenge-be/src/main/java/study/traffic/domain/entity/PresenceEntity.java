package study.traffic.domain.entity;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Table(name = "presence_sessions")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PresenceEntity {
    @EmbeddedId
    private PresenceId id;
    private Long productId;
    private LocalDateTime lastSeen;
}
