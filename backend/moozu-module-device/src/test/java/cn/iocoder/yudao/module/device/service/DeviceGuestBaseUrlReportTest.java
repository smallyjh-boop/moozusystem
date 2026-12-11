package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 网关上报店内访问地址（G2）：只存私网地址、变化才写、老网关不带字段不变、非网关设备忽略 */
class DeviceGuestBaseUrlReportTest {

    private final DeviceMapper mapper = mock(DeviceMapper.class);
    private final DeviceRegistryService service = new DeviceRegistryService();

    DeviceDO device(String type, String url) {
        ReflectionTestUtils.setField(service, "deviceMapper", mapper);
        DeviceDO d = new DeviceDO();
        d.setId(1L);
        d.setDeviceCode("gw");
        d.setDeviceType(type);
        d.setGuestBaseUrl(url);
        return d;
    }

    @Test
    void storesPrivateOnlyAndOnlyWhenChanged() {
        DeviceDO gw = device("GATEWAY", null);
        service.updateGuestBaseUrl(gw, "http://192.168.1.2:8090/");
        verify(mapper).updateGuestBaseUrl(1L, "http://192.168.1.2:8090");
        assertEquals("http://192.168.1.2:8090", gw.getGuestBaseUrl());
        service.updateGuestBaseUrl(gw, "http://192.168.1.2:8090");
        verify(mapper, times(1)).updateGuestBaseUrl(anyLong(), any());
        service.updateGuestBaseUrl(gw, null);
        verify(mapper, times(1)).updateGuestBaseUrl(anyLong(), any());
        service.updateGuestBaseUrl(gw, "http://203.0.113.5:8090");
        verify(mapper).updateGuestBaseUrl(1L, null);
        assertNull(gw.getGuestBaseUrl(), "公网地址不存（清掉旧值）");
        service.updateGuestBaseUrl(gw, "");
        verify(mapper, times(2)).updateGuestBaseUrl(anyLong(), any());
    }

    @Test
    void ignoresNonGateway() {
        service.updateGuestBaseUrl(device("RELAY", null), "http://192.168.1.2:8090");
        verifyNoInteractions(mapper);
    }

}
