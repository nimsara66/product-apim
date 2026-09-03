/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.wso2.am.integration.tests.throttling;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.http.HttpStatus;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.admin.ApiResponse;
import org.wso2.am.integration.clients.admin.api.dto.CustomRuleDTO;
import org.wso2.am.integration.clients.internal.ApiClient;
import org.wso2.am.integration.clients.internal.api.DefaultApi;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.impl.DtoFactory;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpRequestUtil;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.ws.rs.core.MediaType;
import javax.xml.bind.DatatypeConverter;

/**
 * Guards the custom throttling policy key template path end to end for the super tenant, which is the only tenant
 * that may own a custom policy ({@code ThrottlingApiServiceImpl.checkTenantDomainForCustomRules}).
 * <p>
 * The gateway loads key templates by polling {@code GET /internal/data/v1/keyTemplates} as the event hub user, and
 * a request is only ever matched against a custom policy when that map is populated. If key templates stopped
 * reaching the gateway, every custom policy would quietly stop firing and requests would pass instead of being
 * throttled. Both halves of that are asserted here: the key template is served on the internal data API, and the
 * policy actually throttles at the gateway with error code 900806
 * ({@code APIThrottleConstants.CUSTOM_POLICY_THROTTLE_OUT_ERROR_CODE}).
 * <p>
 * The Siddhi query and the key template are deliberately keyed on this API's own context rather than on the user,
 * so the policy can only ever throttle this test's API and cannot affect other tests sharing the server.
 */
public class CustomPolicyKeyTemplateEnforcementTestCase extends APIManagerLifecycleBaseTest {

    private static final Log log = LogFactory.getLog(CustomPolicyKeyTemplateEnforcementTestCase.class);

    private static final String API_NAME = "CustomKeyTemplateGuardAPI";
    private static final String API_CONTEXT = "customKeyTemplateGuard";
    private static final String API_VERSION = "1.0.0";
    private static final String API_END_POINT_RESOURCE = "/customers/123";
    private static final String APP_NAME = "CustomKeyTemplateGuard-Application";
    private static final String POLICY_NAME = "CustomKeyTemplateGuardPolicy";
    private static final String KEY_TEMPLATE = "$apiContext";
    private static final String THROTTLED_API_CONTEXT = "/" + API_CONTEXT + "/" + API_VERSION;
    /** Error code the gateway reports when a custom throttling policy stops a request. */
    private static final String CUSTOM_POLICY_ERROR_CODE = "900806";
    private static final int REQUEST_LIMIT_PER_MINUTE = 3;
    /** org.apache.http.HttpStatus has no constant for 429. */
    private static final int HTTP_RESPONSE_CODE_TOO_MANY_REQUESTS = 429;

    private String apiId;
    private String applicationId;
    private String policyId;
    private String apiInvocationUrl;
    private Map<String, String> apiInvocationRequestHeaders;
    private DefaultApi internalDataApi;

    @Factory(dataProvider = "userModeDataProvider")
    public CustomPolicyKeyTemplateEnforcementTestCase(TestUserMode userMode) {

        this.userMode = userMode;
    }

    @DataProvider
    public static Object[][] userModeDataProvider() {

        // Custom throttling policies are a super tenant only feature by design, which is exactly the premise this
        // test guards, so there is no tenant variant.
        return new Object[][]{new Object[]{TestUserMode.SUPER_TENANT_ADMIN}};
    }

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {

        super.init(userMode);
        internalDataApi = createInternalDataApiClient();

        HttpResponse applicationResponse = restAPIStore.createApplication(APP_NAME,
                "Application used to assert custom policy key template enforcement",
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, ApplicationDTO.TokenTypeEnum.JWT);
        applicationId = applicationResponse.getData();

        String endpointUrl = getGatewayURLHttp() + "jaxrs_basic/services/customers/customerservice";
        APIRequest apiRequest = new APIRequest(API_NAME, API_CONTEXT, new URL(endpointUrl));
        apiRequest.setVersion(API_VERSION);
        apiRequest.setProvider(user.getUserName());
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiRequest.setTier(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiId = createPublishAndSubscribeToAPIUsingRest(apiRequest, restAPIPublisher, restAPIStore, applicationId,
                APIMIntegrationConstants.API_TIER.UNLIMITED);

        ArrayList<String> grantTypes = new ArrayList<>();
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.CLIENT_CREDENTIAL);
        ApplicationKeyDTO applicationKeyDTO = restAPIStore.generateKeys(applicationId,
                APIMIntegrationConstants.DEFAULT_TOKEN_VALIDITY_TIME, null,
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, null, grantTypes);

        apiInvocationUrl = getAPIInvocationURLHttp(API_CONTEXT + "/" + API_VERSION + API_END_POINT_RESOURCE);
        apiInvocationRequestHeaders = new HashMap<>();
        apiInvocationRequestHeaders.put("accept", MediaType.TEXT_XML);
        apiInvocationRequestHeaders.put("Authorization",
                "Bearer " + applicationKeyDTO.getToken().getAccessToken());

        waitForAPIDeploymentSync(user.getUserName(), API_NAME, API_VERSION, APIMIntegrationConstants.IS_API_EXISTS);

        HttpResponse response = HttpRequestUtil.doGet(apiInvocationUrl, apiInvocationRequestHeaders);
        Assert.assertEquals(response.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "The API must be invocable before the custom policy is added. Response: " + response.getData());
    }

    @Test(groups = {"wso2.am"}, description = "The key template of a custom policy is served on the internal data "
            + "API that gateway nodes poll")
    public void testKeyTemplateIsServedOnInternalDataApi() throws Exception {

        String siddhiQuery = "FROM RequestStream\n"
                + "SELECT userId, ( apiContext == '" + THROTTLED_API_CONTEXT + "' ) AS isEligible, "
                + "str:concat(apiContext,'') as throttleKey\n"
                + "INSERT INTO EligibilityStream; \n\n"
                + "FROM EligibilityStream[isEligible==true]#throttler:timeBatch(1 min) \n"
                + "SELECT throttleKey, (count(userId) >= " + REQUEST_LIMIT_PER_MINUTE + ") as isThrottled, "
                + "expiryTimeStamp group by throttleKey \n"
                + "INSERT ALL EVENTS into ResultStream;";
        CustomRuleDTO customRuleDTO = DtoFactory.createCustomThrottlePolicyDTO(POLICY_NAME,
                "Guards that custom policy key templates reach the gateway", false, siddhiQuery, KEY_TEMPLATE);

        ApiResponse<CustomRuleDTO> addedPolicy = restAPIAdmin.addCustomThrottlingPolicy(customRuleDTO);
        Assert.assertEquals(addedPolicy.getStatusCode(), HttpStatus.SC_CREATED,
                "Could not create the custom throttling policy");
        policyId = addedPolicy.getData().getPolicyId();
        Assert.assertNotNull(policyId, "The created custom throttling policy has no policy id");

        boolean served = false;
        for (int attempt = 0; attempt < 20 && !served; attempt++) {
            List<String> keyTemplates = internalDataApi.keyTemplatesGet();
            served = keyTemplates != null && keyTemplates.contains(KEY_TEMPLATE);
            if (!served) {
                Thread.sleep(3000L);
            }
        }
        Assert.assertTrue(served, "The key template " + KEY_TEMPLATE + " of the custom policy was not returned by "
                + "the internal keyTemplates data API");
    }

    @Test(groups = {"wso2.am"}, description = "A custom throttling policy throttles the gateway once its key "
            + "template is in play", dependsOnMethods = "testKeyTemplateIsServedOnInternalDataApi")
    public void testCustomPolicyThrottlesAtTheGateway() throws Exception {

        // The traffic manager evaluates the policy from published request events, so throttling engages a little
        // after the limit is first crossed. Requests keep flowing here so the count stays over the limit for
        // whatever one minute window the evaluation lands in.
        HttpResponse response = null;
        boolean throttled = false;
        for (int attempt = 0; attempt < 60 && !throttled; attempt++) {
            response = HttpRequestUtil.doGet(apiInvocationUrl, apiInvocationRequestHeaders);
            throttled = response.getResponseCode() == HTTP_RESPONSE_CODE_TOO_MANY_REQUESTS;
            if (!throttled) {
                Thread.sleep(1000L);
            }
        }
        Assert.assertTrue(throttled, "The custom throttling policy never throttled the API. Last response: "
                + (response == null ? "none" : response.getResponseCode() + " " + response.getData()));
        Assert.assertTrue(response.getData().contains(CUSTOM_POLICY_ERROR_CODE),
                "The throttled response did not carry the custom policy error code " + CUSTOM_POLICY_ERROR_CODE
                        + ". Response: " + response.getData());
    }

    /**
     * Builds a client for the internal data web app the same way the framework builds {@code restAPIInternal}:
     * basic auth as the super tenant key manager admin, which is the identity the event hub clients use.
     */
    private DefaultApi createInternalDataApiClient() throws Exception {

        String username = superTenantKeyManagerContext.getContextTenant().getContextUser().getUserName();
        String password = superTenantKeyManagerContext.getContextTenant().getContextUser().getPassword();
        String basicEncoded = DatatypeConverter
                .printBase64Binary((username + ':' + password).getBytes(StandardCharsets.UTF_8));
        ApiClient apiClient = new ApiClient();
        apiClient.addDefaultHeader("Authorization", "Basic " + basicEncoded);
        apiClient.setBasePath(keyManagerHTTPSURL + "internal/data/v1");
        return new DefaultApi(apiClient);
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {

        if (policyId != null) {
            try {
                restAPIAdmin.deleteCustomThrottlingPolicy(policyId);
            } catch (Exception e) {
                log.warn("Could not remove the custom throttling policy " + policyId, e);
            }
        }
        restAPIStore.deleteApplication(applicationId);
        undeployAndDeleteAPIRevisionsUsingRest(apiId, restAPIPublisher);
        restAPIPublisher.deleteAPI(apiId);
    }
}
