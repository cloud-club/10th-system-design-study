package study.traffic.service;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import study.traffic.config.TrafficProperties.PresenceSettings;
import study.traffic.domain.Heartbeat;
import study.traffic.domain.PresenceCount;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;
import study.traffic.repository.PresenceRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReadAndPresenceServiceTest {

    @Test
    void invalidProductHeartbeatRejectedInMemoryWithoutTouchingDatabase() {
        PresenceRepository repo = mock(PresenceRepository.class);
        StoreReadSnapshotService snapshots = mock(StoreReadSnapshotService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        PresenceSettings settings = new PresenceSettings(true, 250L, 500, 10000L, 2000);

        when(snapshots.hasProduct(999L)).thenReturn(false);

        PresenceService service = new PresenceService(repo, snapshots, settings, jdbc, tx);
        Heartbeat invalid = new Heartbeat(UUID.randomUUID(), UUID.randomUUID(), 999L);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.heartbeat(invalid));
        assertEquals(BusinessErrorCode.INVALID_PRESENCE_PRODUCT, ex.getCode());
        verify(repo, never()).refresh(anyString(), anyString(), any());
    }

    @Test
    void productPresenceUsesSnapshotWithoutRedundantSalesAggregation() {
        PresenceRepository repo = mock(PresenceRepository.class);
        StoreReadSnapshotService snapshots = mock(StoreReadSnapshotService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        PresenceSettings settings = new PresenceSettings(true, 250L, 500, 10000L, 2000);

        when(snapshots.hasProduct(1L)).thenReturn(true);
        when(snapshots.activeUsersForProduct(1L)).thenReturn(new PresenceCount(42L));
        when(snapshots.hasProduct(404L)).thenReturn(false);

        PresenceService service = new PresenceService(repo, snapshots, settings, jdbc, tx);

        assertEquals(42L, service.countActiveUsersForProduct(1L).count());
        BusinessException ex = assertThrows(BusinessException.class, () -> service.countActiveUsersForProduct(404L));
        assertEquals(BusinessErrorCode.PRODUCT_NOT_FOUND, ex.getCode());
    }

    @Test
    void microBatchCoalescesDuplicateTabHeartbeatsIntoSingleBatchFlush() {
        PresenceRepository repo = mock(PresenceRepository.class);
        StoreReadSnapshotService snapshots = mock(StoreReadSnapshotService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        PresenceSettings settings = new PresenceSettings(true, 250L, 500, 10000L, 2000);

        when(snapshots.hasProduct(1L)).thenReturn(true);
        when(snapshots.hasProduct(2L)).thenReturn(true);
        doAnswer(inv -> {
            inv.<java.util.function.Consumer<TransactionStatus>>getArgument(0).accept(mock(TransactionStatus.class));
            return null;
        }).when(tx).executeWithoutResult(any());

        PresenceService service = new PresenceService(repo, snapshots, settings, jdbc, tx);
        UUID user = UUID.randomUUID();
        UUID tab = UUID.randomUUID();

        // Same (user, tab) updated twice before flush -> coalesced into 1 row
        service.heartbeat(new Heartbeat(user, tab, 1L));
        service.heartbeat(new Heartbeat(user, tab, 2L));
        service.flushBufferedHeartbeats();

        verify(jdbc, times(1)).<Object>batchUpdate(
                anyString(),
                org.mockito.ArgumentMatchers.argThat(batch -> batch.size() == 1),
                anyInt(),
                org.mockito.ArgumentMatchers.any());
    }
}
