/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.utils;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_VERTEXAI_ADC_DISABLED_MESSAGE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_VERTEXAI_ADC_ENABLED;
import static org.opensearch.ml.utils.AuthConfigTestFixtures.clusterState;
import static org.opensearch.ml.utils.AuthConfigTestFixtures.googleCloud;
import static org.opensearch.ml.utils.AuthConfigTestFixtures.googleCloudAdc;
import static org.opensearch.ml.utils.AuthConfigTestFixtures.http;
import static org.opensearch.ml.utils.AuthConfigTestFixtures.jwtBearer;
import static org.opensearch.ml.utils.AuthConfigTestFixtures.pairs;
import static org.opensearch.ml.utils.AuthConfigTestFixtures.parameters;

import java.util.Map;
import java.util.function.Supplier;

import org.junit.Before;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.Version;
import org.opensearch.cluster.ClusterState;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.CommonValue;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.GoogleCloudConnector;
import org.opensearch.ml.common.connector.auth.OAuth2AuthConfig;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.test.OpenSearchTestCase;

/**
 * Write-time checks of {@code plugins.ml_commons.connector.vertexai_adc_enabled}: a {@code google_cloud} connector
 * that uses application default credentials ({@code auth_mode: adc} and no {@code auth_config}) is written only
 * while the setting is on, and an update is judged on the connector it leaves behind.
 */
public class ConnectorProtocolValidatorAdcTests extends OpenSearchTestCase {

    private static final Map<String, String> ADC = Map.of(GoogleCloudConnector.AUTH_MODE_FIELD, GoogleCloudConnector.AUTH_MODE_ADC);

    @Mock
    private MLFeatureEnabledSetting setting;

    private Supplier<ClusterState> state;

    @Before
    @SuppressWarnings("unchecked")
    public void setup() {
        MockitoAnnotations.openMocks(this);
        state = mock(Supplier.class);
        when(state.get()).thenReturn(clusterState(Version.CURRENT, CommonValue.VERSION_3_11_0));
        when(setting.isVertexAIConnectorEnabled()).thenReturn(true);
        when(setting.isConnectorAuthEnabled()).thenReturn(true);
    }

    private void adcEnabled(boolean enabled) {
        when(setting.isVertexAIAdcEnabled()).thenReturn(enabled);
    }

    private void validateAuth(String protocol, OAuth2AuthConfig authConfig, Map<String, String> parameters) {
        ConnectorProtocolValidator.validateAuth(protocol, authConfig, parameters, setting, state);
    }

    private void afterUpdate(Connector stored, String protocol, OAuth2AuthConfig updated, Map<String, String> parameters) {
        ConnectorProtocolValidator.validateAuthAfterUpdate(stored, protocol, updated, null, parameters, setting, state);
    }

    private static void assertAdcForbidden(Runnable call) {
        OpenSearchStatusException e = expectThrows(OpenSearchStatusException.class, call::run);
        assertEquals(RestStatus.FORBIDDEN, e.status());
        assertEquals(ML_COMMONS_VERTEXAI_ADC_DISABLED_MESSAGE, e.getMessage());
        assertTrue(e.getMessage().contains(ML_COMMONS_VERTEXAI_ADC_ENABLED.getKey()));
    }

    public void testValidateAuth_adcConnector_isForbiddenWhileTheSettingIsOff() {
        adcEnabled(false);

        assertAdcForbidden(() -> validateAuth(ConnectorProtocols.GOOGLE_CLOUD, null, ADC));
    }

    public void testValidateAuth_adcConnector_isAcceptedWhileTheSettingIsOn_withoutReadingTheAuthSettingOrClusterState() {
        adcEnabled(true);

        validateAuth(ConnectorProtocols.GOOGLE_CLOUD, null, ADC);
        verify(setting, never()).isConnectorAuthEnabled();
        verify(state, never()).get();
    }

    public void testValidateAuth_authModeIsMatchedIgnoringCase_asTheConnectorReadsIt() {
        adcEnabled(false);

        assertAdcForbidden(() -> validateAuth(ConnectorProtocols.GOOGLE_CLOUD, null, Map.of(GoogleCloudConnector.AUTH_MODE_FIELD, "ADC")));
    }

    public void testValidateAuth_serviceAccountConnector_isNotGatedByTheSetting() {
        adcEnabled(false);

        validateAuth(ConnectorProtocols.GOOGLE_CLOUD, null, parameters());
        validateAuth(ConnectorProtocols.GOOGLE_CLOUD, null, null);
        verify(setting, never()).isVertexAIAdcEnabled();
    }

    public void testValidateAuth_explicitAuthConfigWinsOverAuthMode_soTheConnectorIsNotAdc() {
        adcEnabled(false);

        validateAuth(ConnectorProtocols.GOOGLE_CLOUD, jwtBearer(), ADC);
        verify(setting, never()).isVertexAIAdcEnabled();
    }

    public void testValidateAuth_authModeOnAnotherProtocol_isAnOrdinaryParameter() {
        adcEnabled(false);

        validateAuth(ConnectorProtocols.HTTP, null, ADC);
        verify(setting, never()).isVertexAIAdcEnabled();
    }

    public void testAfterUpdate_parametersOnlyUpdateThatTurnsAdcOn_isForbiddenWhileTheSettingIsOff() {
        adcEnabled(false);

        assertAdcForbidden(() -> afterUpdate(googleCloud(), null, null, ADC));
    }

    public void testAfterUpdate_parametersOnlyUpdateThatTurnsAdcOn_isAcceptedWhileTheSettingIsOn() {
        adcEnabled(true);

        afterUpdate(googleCloud(), null, null, ADC);
    }

    public void testAfterUpdate_protocolChangeOntoGoogleCloudWithStoredAuthModeAdc_turnsAdcOn() {
        adcEnabled(false);
        Connector stored = http(null, pairs(GoogleCloudConnector.AUTH_MODE_FIELD, GoogleCloudConnector.AUTH_MODE_ADC), null);

        assertAdcForbidden(() -> afterUpdate(stored, ConnectorProtocols.GOOGLE_CLOUD, null, null));
    }

    public void testAfterUpdate_storedAdcConnector_isLeftAloneOnAnUnrelatedUpdate() {
        adcEnabled(false);

        afterUpdate(googleCloudAdc(), null, null, pairs("model", "y"));
        afterUpdate(googleCloudAdc(), null, null, null);
        afterUpdate(googleCloudAdc(), ConnectorProtocols.GOOGLE_CLOUD, null, ADC);
        verify(setting, never()).isVertexAIAdcEnabled();
    }

    public void testAfterUpdate_updateThatLeavesAdc_isNotGatedByTheSetting() {
        adcEnabled(false);

        // An explicit auth_config wins over auth_mode; adding one needs the credential in the same request.
        ConnectorProtocolValidator.validateAuthAfterUpdate(googleCloudAdc(), null, jwtBearer(), Map.of("k", "v"), null, setting, state);
        afterUpdate(googleCloudAdc(), null, null, pairs(GoogleCloudConnector.AUTH_MODE_FIELD, "key"));
        verify(setting, never()).isVertexAIAdcEnabled();
    }
}
