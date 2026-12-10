package cn.iocoder.yudao.module.infra.service.file;

import cn.hutool.core.io.resource.ResourceUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.infra.controller.admin.file.FileController;
import cn.iocoder.yudao.module.infra.controller.admin.file.vo.file.FileCreateReqVO;
import cn.iocoder.yudao.module.infra.controller.admin.file.vo.file.FilePageReqVO;
import cn.iocoder.yudao.module.infra.dal.dataobject.file.FileDO;
import cn.iocoder.yudao.module.infra.dal.mysql.file.FileMapper;
import cn.iocoder.yudao.module.infra.framework.file.core.client.FileClient;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

import static cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertServiceException;
import static cn.iocoder.yudao.module.infra.enums.ErrorCodeConstants.FILE_NOT_EXISTS;
import static cn.iocoder.yudao.module.infra.enums.ErrorCodeConstants.FILE_PATH_INVALID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * moozu 补丁：文件按租户隔离（存储路径前缀）+ 下载需要登录且只能读本租户文件，公开文件需显式选择。
 */
@Import({FileServiceImpl.class})
class FileTenantIsolationTest extends BaseDbUnitTest {

    @Resource
    private FileServiceImpl fileService;
    @Resource
    private FileMapper fileMapper;
    @MockitoBean
    private FileConfigService fileConfigService;

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    private FileClient mockMasterClient() throws Exception {
        FileClient client = mock(FileClient.class);
        when(fileConfigService.getMasterFileClient()).thenReturn(client);
        when(fileConfigService.getFileClient(anyLong())).thenReturn(client);
        when(client.getId()).thenReturn(10L);
        when(client.upload(any(InputStream.class), anyLong(), anyString(), anyString()))
                .thenAnswer(inv -> "url:" + inv.getArgument(2));
        when(client.upload(any(byte[].class), anyString(), anyString())).thenAnswer(inv -> "url:" + inv.getArgument(1));
        return client;
    }

    private String upload(Long tenantId, boolean publicAccess) {
        byte[] content = ResourceUtil.readBytes("file/erweima.jpg");
        String url = TenantUtils.execute(tenantId, () -> fileService.createFile(new ByteArrayInputStream(content),
                content.length, "a.jpg", "avatar", null, publicAccess));
        return url.substring("url:".length());
    }

    @Test
    void uploadedPathCarriesTenantAndPublicFlag() throws Exception {
        mockMasterClient();
        assertTrue(upload(1L, false).startsWith("tenant-1/avatar/"));
        assertTrue(upload(1L, true).startsWith("public/tenant-1/avatar/"));
        // byte[] 上传（FileApi）同样带租户前缀，默认不公开
        byte[] content = ResourceUtil.readBytes("file/erweima.jpg");
        String url = TenantUtils.execute(2L, () -> fileService.createFile(content, "b.jpg", null, null));
        assertTrue(url.startsWith("url:tenant-2/"), url);
        // 目录不能伪造前缀：在租户 1 里传 public/tenant-2，仍落在 tenant-1 下（不公开、不属于租户 2）
        String forged = TenantUtils.execute(1L, () -> fileService.createFile(new ByteArrayInputStream(content),
                content.length, "c.jpg", "public/tenant-2", null, false)).substring("url:".length());
        assertTrue(forged.startsWith("tenant-1/public/tenant-2/"), forged);
        assertFalse(FileTenantPathUtils.isPublic(forged));
        assertFalse(FileTenantPathUtils.belongsTo(forged, 2L));
        // 没有租户上下文时，目录不能占用保留首段
        assertServiceException(() -> fileService.createFile(content, "d.jpg", "tenant-2", null), FILE_PATH_INVALID);
        assertServiceException(() -> fileService.createFile(content, "d.jpg", "public", null), FILE_PATH_INVALID);
        // 预签名上传同样带前缀
        FileClient client = fileConfigService.getMasterFileClient();
        when(client.presignPutUrl(anyString())).thenReturn("upload-url");
        assertTrue(TenantUtils.execute(3L, () -> fileService.presignPutUrl("e.jpg", null, false)).getPath().startsWith("tenant-3/"));
        assertTrue(TenantUtils.execute(3L, () -> fileService.presignPutUrl("e.jpg", null, true)).getPath().startsWith("public/tenant-3/"));
    }

    @Test
    void fileRecordsAreFilteredByTenant() throws Exception {
        FileClient client = mockMasterClient();
        String own = upload(1L, false);
        String ownPublic = upload(1L, true);
        String other = upload(2L, false);
        FileDO otherFile = fileMapper.selectOne(FileDO::getPath, other);
        FileDO ownFile = fileMapper.selectOne(FileDO::getPath, own);

        PageResult<FileDO> page = TenantUtils.execute(1L, () -> fileService.getFilePage(new FilePageReqVO()));
        assertEquals(2, page.getTotal());
        assertTrue(page.getList().stream().allMatch(f -> f.getPath().equals(own) || f.getPath().equals(ownPublic)));
        // 平台（ignore）可以看全部
        assertEquals(3, TenantUtils.execute(1L, () -> TenantUtils.executeIgnore(() -> fileService.getFilePage(new FilePageReqVO()))).getTotal());

        // 别的租户的文件：查、删都按不存在处理，存储里的文件也不会被删
        assertServiceException(() -> TenantUtils.execute(1L, () -> fileService.getFile(otherFile.getId())), FILE_NOT_EXISTS);
        assertServiceException(() -> TenantUtils.execute(1L, () -> {
            fileService.deleteFile(otherFile.getId());
            return null;
        }), FILE_NOT_EXISTS);
        assertServiceException(() -> TenantUtils.execute(1L, () -> {
            fileService.deleteFileList(List.of(ownFile.getId(), otherFile.getId()));
            return null;
        }), FILE_NOT_EXISTS);
        verify(client, never()).delete(anyString());
        assertNotNull(fileMapper.selectById(otherFile.getId()));
        // 自己的文件正常
        assertEquals(own, TenantUtils.execute(1L, () -> fileService.getFile(ownFile.getId())).getPath());

        // 前端直传登记：路径必须属于当前租户
        FileCreateReqVO reqVO = new FileCreateReqVO();
        reqVO.setConfigId(10L);
        reqVO.setName("x.jpg");
        reqVO.setUrl("https://x/x.jpg");
        reqVO.setSize(1L);
        reqVO.setPath("tenant-2/avatar/x.jpg");
        assertServiceException(() -> TenantUtils.execute(1L, () -> fileService.createFile(reqVO)), FILE_PATH_INVALID);
        reqVO.setPath("avatar/x.jpg");
        assertServiceException(() -> TenantUtils.execute(1L, () -> fileService.createFile(reqVO)), FILE_PATH_INVALID);
        reqVO.setPath("tenant-1/avatar/x.jpg");
        assertNotNull(TenantUtils.execute(1L, () -> fileService.createFile(reqVO)));
    }

    // ========== 下载接口 ==========

    private MockHttpServletResponse download(String path) throws Exception {
        FileController controller = new FileController();
        ReflectionTestUtils.setField(controller, "fileService", fileService);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin-api/infra/file/10/get/" + path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.getFileContent(request, response, 10L);
        return response;
    }

    private void login(Long tenantId) {
        LoginUser user = new LoginUser();
        user.setId(100L);
        user.setUserType(2);
        user.setTenantId(tenantId);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, Collections.emptyList()));
    }

    @Test
    void downloadRequiresLoginAndSameTenantUnlessPublic() throws Exception {
        FileClient client = mockMasterClient();
        when(client.getStream(anyString())).thenAnswer(inv -> new ByteArrayInputStream(new byte[]{1, 2, 3}));
        String own = upload(1L, false);
        String ownPublic = upload(1L, true);
        String other = upload(2L, false);

        // 匿名：私有文件 401，公开文件可读
        assertEquals(401, download(own).getStatus());
        assertEquals(200, download(ownPublic).getStatus());
        assertArrayEquals(new byte[]{1, 2, 3}, download(ownPublic).getContentAsByteArray());
        // 修补前的历史文件（无租户前缀）：匿名也读不到
        assertEquals(401, download("20260101/legacy.jpg").getStatus());

        // 租户 1 登录：能读自己的，读不到租户 2 的、读不到无前缀的历史文件
        login(1L);
        assertEquals(200, download(own).getStatus());
        assertEquals(404, download(other).getStatus());
        assertEquals(404, download("20260101/legacy.jpg").getStatus());
        // 目录穿越绕过前缀校验：拒绝
        assertServiceException(() -> download("tenant-1/../tenant-2/a.jpg"), FILE_PATH_INVALID);
        assertServiceException(() -> download("public/tenant-1/../../tenant-2/a.jpg"), FILE_PATH_INVALID);
        // 只有通过校验的路径才会打开文件流
        verify(client, never()).getStream(eq(other));
    }

    @Test
    void canReadRules() {
        LoginUser t1 = new LoginUser();
        t1.setId(1L);
        t1.setTenantId(1L);
        assertTrue(FileTenantPathUtils.canRead("public/tenant-2/a.jpg", null, true));
        assertFalse(FileTenantPathUtils.canRead("tenant-1/a.jpg", null, true));
        assertTrue(FileTenantPathUtils.canRead("tenant-1/a.jpg", t1, true));
        assertFalse(FileTenantPathUtils.canRead("tenant-10/a.jpg", t1, true), "前缀必须精确到租户段");
        assertFalse(FileTenantPathUtils.canRead("tenant-2/a.jpg", t1, true));
        assertFalse(FileTenantPathUtils.canRead("a.jpg", t1, true));
        // 未开启多租户：登录即可
        assertTrue(FileTenantPathUtils.canRead("a.jpg", t1, false));
        assertFalse(FileTenantPathUtils.canRead("a.jpg", null, false));
    }

}
