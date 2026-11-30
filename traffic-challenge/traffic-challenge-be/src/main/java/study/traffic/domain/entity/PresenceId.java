package study.traffic.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.util.UUID;

@Embeddable
public record PresenceId(
        @JdbcTypeCode(SqlTypes.CHAR) @Column(length = 36) UUID userId,
        @JdbcTypeCode(SqlTypes.CHAR) @Column(length = 36) UUID tabId) implements Serializable {}
