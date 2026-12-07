package com.spacetime.admin.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spacetime.admin.dto.request.AppConfigBatchReq;
import com.spacetime.common.dao.AppConfigDao;
import com.spacetime.common.dao.ContentOperationLogDao;
import com.spacetime.common.entity.AppConfig;
import com.spacetime.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PRD01 字段与文案配置保存")
class AppConfigAdminServiceImplTest {

    @Mock
    private AppConfigDao appConfigDao;
    @Mock
    private ContentOperationLogDao contentOperationLogDao;

    private AppConfigAdminServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AppConfigAdminServiceImpl(appConfigDao, contentOperationLogDao, new ObjectMapper());
    }

    @Test
    @DisplayName("固定展示字段不能被关闭")
    void batchSave_shouldRejectHiddenFixedVisibleField() {
        AppConfigBatchReq req = request("{\"rows\":[{\"fieldId\":\"height\",\"visible\":false,\"required\":false,\"scoreEnabled\":true}]}");

        assertThatThrownBy(() -> service.batchSave(req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("height")
                .hasMessageContaining("固定展示");

        verify(appConfigDao, never()).upsert(any());
    }

    @Test
    @DisplayName("固定必填字段不能改为选填")
    void batchSave_shouldRejectOptionalFixedRequiredField() {
        AppConfigBatchReq req = request("{\"rows\":[{\"fieldId\":\"identityType\",\"visible\":true,\"required\":false,\"scoreEnabled\":true}]}");

        assertThatThrownBy(() -> service.batchSave(req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("identityType")
                .hasMessageContaining("固定必填");

        verify(appConfigDao, never()).upsert(any());
    }

    @Test
    @DisplayName("现居地区县已退出采集后允许配置为选填")
    void batchSave_shouldAllowOptionalLocationDistrictField() {
        AppConfigBatchReq req = request("{\"rows\":[{\"fieldId\":\"locationDistrict\",\"visible\":true,\"required\":false,\"scoreEnabled\":true}]}");

        service.batchSave(req);

        verify(appConfigDao).upsert(any());
        verify(contentOperationLogDao).insert(any());
    }

    @Test
    @DisplayName("身高固定展示但允许配置为选填")
    void batchSave_shouldAllowOptionalFixedVisibleField() {
        AppConfigBatchReq req = request("{\"rows\":[{\"fieldId\":\"height\",\"visible\":true,\"required\":false,\"scoreEnabled\":true}]}");

        service.batchSave(req);

        verify(appConfigDao).upsert(any());
        verify(contentOperationLogDao).insert(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"prd01.copy.rules", "prd01.text.length.rules"})
    @DisplayName("提交部分文案时保留其余文案和原有元数据")
    void batchSave_shouldMergeCopyRowsByKey(String key) throws Exception {
        AppConfig existing = new AppConfig();
        existing.setId(32L);
        existing.setConfigValue("""
                {"revision":1,"rows":[
                    {"copyKey":"core_access_profile_incomplete","content":"旧提示","enabled":true,"scene":"准入提示"},
                    {"copyKey":"verification_nav_title","content":"认证","enabled":true}
                ]}
                """);
        when(appConfigDao.selectByKeyForUpdate(key)).thenReturn(existing);
        AppConfigBatchReq req = copyRequest(key, """
                {"rows":[{"copyKey":"core_access_profile_incomplete","content":"新提示","enabled":true}]}
                """);

        service.batchSave(req);

        ArgumentCaptor<AppConfig> saved = ArgumentCaptor.forClass(AppConfig.class);
        verify(appConfigDao).upsert(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo(existing.getId());
        JsonNode actual = new ObjectMapper().readTree(saved.getValue().getConfigValue());
        assertThat(actual.path("revision").asInt()).isEqualTo(1);
        assertThat(actual.path("rows").size()).isEqualTo(2);
        assertThat(actual.at("/rows/0/content").asText()).isEqualTo("新提示");
        assertThat(actual.at("/rows/0/scene").asText()).isEqualTo("准入提示");
        assertThat(actual.at("/rows/1/copyKey").asText()).isEqualTo("verification_nav_title");
        assertThat(actual.at("/rows/1/content").asText()).isEqualTo("认证");
        assertThat(actual.at("/rows/1/enabled").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("文案键重复时拒绝保存")
    void batchSave_shouldRejectDuplicateCopyKeys() {
        AppConfigBatchReq req = copyRequest("prd01.copy.rules", """
                {"rows":[{"copyKey":"verification_nav_title"},{"copyKey":"verification_nav_title"}]}
                """);

        assertThatThrownBy(() -> service.batchSave(req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("文案键不能为空或重复");
        verify(appConfigDao, never()).upsert(any());
    }

    private AppConfigBatchReq copyRequest(String key, String value) {
        AppConfigBatchReq req = request(value);
        AppConfigBatchReq.AppConfigItem item = req.getItems().get(0);
        item.setConfigKey(key);
        item.setConfigGroup("PRD01_AUDIT");
        return req;
    }

    private AppConfigBatchReq request(String configValue) {
        AppConfigBatchReq.AppConfigItem item = new AppConfigBatchReq.AppConfigItem();
        item.setConfigKey("prd01.profile.fieldSettings");
        item.setConfigValue(configValue);
        item.setConfigGroup("PRD01_PROFILE_FIELD");
        item.setConfigType("JSON");
        item.setPublicVisible(0);
        item.setStatus("ENABLED");
        item.setRemark("字段展示、必填、计分配置");

        AppConfigBatchReq req = new AppConfigBatchReq();
        req.setItems(List.of(item));
        req.setTabName("字段配置");
        req.setChangeReason("测试字段固定矩阵");
        return req;
    }
}
