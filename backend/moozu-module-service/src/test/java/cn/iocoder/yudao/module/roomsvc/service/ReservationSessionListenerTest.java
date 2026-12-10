package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.trade.api.RoomSessionQueryApi;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** C1：主会话结清 / 取消时，并入（MERGED）会话的"已到店"预订一并完成 */
class ReservationSessionListenerTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 14, 0);

    private final ReservationMapper reservationMapper = mock(ReservationMapper.class);
    private final RoomSessionQueryApi queryApi = mock(RoomSessionQueryApi.class);
    private final ReservationSessionListener listener = new ReservationSessionListener();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<RoomSessionQueryApi> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(queryApi);
        ReflectionTestUtils.setField(listener, "svcReservationMapper", reservationMapper);
        ReflectionTestUtils.setField(listener, "svcRoomSessionQueryApi", provider);
    }

    private static RoomSessionEvent event(RoomSessionEvent.Type type) {
        return new RoomSessionEvent(type, 1L, 11L, 100L, List.of(), List.of(5L), NOW);
    }

    @Test
    void closedCompletesMainAndMergedSessions() {
        when(queryApi.listMergedSessionIds(100L)).thenReturn(List.of(201L, 202L));
        listener.onRoomSession(event(RoomSessionEvent.Type.CLOSED));
        verify(reservationMapper).completeBySession(eq(100L), eq(NOW), anyString());
        verify(reservationMapper).completeBySession(eq(201L), eq(NOW), contains("并房"));
        verify(reservationMapper).completeBySession(eq(202L), eq(NOW), contains("并房"));
    }

    @Test
    void cancelledAlsoCompletesMerged() {
        when(queryApi.listMergedSessionIds(100L)).thenReturn(List.of(201L));
        listener.onRoomSession(event(RoomSessionEvent.Type.CANCELLED));
        verify(reservationMapper).completeBySession(eq(100L), eq(NOW), contains("误开台"));
        verify(reservationMapper).completeBySession(eq(201L), eq(NOW), contains("并房"));
    }

    @Test
    void otherEventsIgnored() {
        listener.onRoomSession(event(RoomSessionEvent.Type.OPENED));
        verifyNoInteractions(reservationMapper, queryApi);
    }

}
