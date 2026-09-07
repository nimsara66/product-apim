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
import org.wso2.am.integration.clients.admin.api.dto.BlockingConditionDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpRequestUtil;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;
import org.wso2.carbon.utils.multitenancy.MultitenantConstants;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.ws.rs.core.MediaType;

/**
 * Asserts that every deny (blocking) condition type is actually enforced at the gateway, for the super tenant and
 * for a tenant. The suite already covers the admin REST CRUD for deny policies, but nothing asserted that a stored
 * condition reaches the gateway and stops traffic, so the whole block-condition retrieval path was unguarded.
 * <p>
 * A blocked request is answered with HTTP 403 and the API Manager throttling error code 900805
 * ({@code APIThrottleConstants.BLOCKED_ERROR_CODE}, reason {@code REQUEST_BLOCKED}). 900806 is a different code,
 * it belongs to custom policy throttling.
 */
public class BlockConditionEnforcementTestCase extends APIManagerLifecycleBaseTest {

    private static final Log log = LogFactory.getLog(BlockConditionEnforcementTestCase.class);

    private static final String API_NAME = "BlockConditionEnforcementAPI";
    private static final String API_CONTEXT = "blockConditionEnforcement";
    private static final String API_VERSION = "1.0.0";
    private static final String API_END_POINT_RESOURCE = "/customers/123";
    private static final String APP_NAME = "BlockConditionEnforcement-Application";
    /** Error code the gateway reports when a request is stopped by a blocking condition. */
    private static final String BLOCKED_ERROR_CODE = "900805";
    /**
     * The gateway resolves the client IP from X-Forwarded-For when it is present
     * ({@code GatewayUtils.getClientIp}). Pinning it makes the IP condition deterministic regardless of whether the
     * local loopback presents as IPv4 or IPv6, and keeps the condition off 127.0.0.1 so no other test can be caught
     * by it.
     */
    private static final String CLIENT_IP = "10.100.7.77";
    private static final int POLL_ATTEMPTS = 20;
    private static final long POLL_INTERVAL_MILLIS = 3000L;

    private final List<String> addedConditionIds = new ArrayList<>();
    private String apiId;
    private String applicationId;
    private String apiInvocationUrl;
    private Map<String, String> apiInvocationRequestHeaders;
    private String appName;
    private String blockedApiContext;

    @Factory(dataProvider = "userModeDataProvider")
    public BlockConditionEnforcementTestCase(TestUserMode userMode) {

        this.userMode = userMode;
    }

    @DataProvider
    public static Object[][] userModeDataProvider() {

        return new Object[][]{
                new Object[]{TestUserMode.SUPER_TENANT_ADMIN},
                new Object[]{TestUserMode.TENANT_ADMIN},
        };
    }

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {

        super.init(userMode);
        boolean isSuperTenant = MultitenantConstants.SUPER_TENANT_DOMAIN_NAME.equals(user.getUserDomain());
        appName = isSuperTenant ? APP_NAME : APP_NAME + "-tenant";

        HttpResponse applicationResponse = restAPIStore.createApplication(appName,
                "Application used to assert deny policy enforcement at the gateway",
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

        // The stored API context carries the /t/<tenant> prefix outside the super tenant, and the deny policy for
        // an API is matched on the versioned context. The publisher returns the context without the version, so
        // the version is appended to reach the value the admin API validates and the gateway compares against.
        blockedApiContext = restAPIPublisher.getAPIByID(apiId).getContext() + "/" + API_VERSION;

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
        apiInvocationRequestHeaders.put("X-FORWARDED-FOR", CLIENT_IP);

        waitForAPIDeploymentSync(user.getUserName(), API_NAME, API_VERSION, APIMIntegrationConstants.IS_API_EXISTS);

        HttpResponse response = HttpRequestUtil.doGet(apiInvocationUrl, apiInvocationRequestHeaders);
        Assert.assertEquals(response.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "The API must be invocable before any blocking condition is added. Response: " + response.getData());
    }

    @Test(groups = {"wso2.am"}, description = "An API deny policy blocks invocations of that API at the gateway")
    public void testApiBlockingConditionIsEnforced() throws Exception {

        String conditionId = addBlockingCondition(BlockingConditionDTO.ConditionTypeEnum.API, blockedApiContext);
        assertInvocationEventuallyBlocked("API condition on " + blockedApiContext);
        deleteBlockingCondition(conditionId);
        assertInvocationEventuallyAllowed("API condition on " + blockedApiContext);
    }

    @Test(groups = {"wso2.am"}, description = "An application deny policy blocks invocations made with that "
            + "application's token", dependsOnMethods = "testApiBlockingConditionIsEnforced")
    public void testApplicationBlockingConditionIsEnforced() throws Exception {

        // The gateway builds the application blocking key as <application owner>:<application name>, and the
        // owner is the AM_SUBSCRIBER.USER_ID value, which carries the tenant domain outside the super tenant.
        String conditionValue = user.getUserName() + ":" + appName;
        String conditionId = addBlockingCondition(BlockingConditionDTO.ConditionTypeEnum.APPLICATION, conditionValue);
        assertInvocationEventuallyBlocked("APPLICATION condition on " + conditionValue);
        deleteBlockingCondition(conditionId);
        assertInvocationEventuallyAllowed("APPLICATION condition on " + conditionValue);
    }

    @Test(groups = {"wso2.am"}, description = "A user deny policy blocks invocations made by that user",
            dependsOnMethods = "testApplicationBlockingConditionIsEnforced")
    public void testUserBlockingConditionIsEnforced() throws Exception {

        // The admin API stores a user condition tenant qualified, so the plain user name is sent here and the
        // product appends the caller's tenant domain to produce the key the gateway compares against.
        String conditionValue = user.getUserName();
        String conditionId = addBlockingCondition(BlockingConditionDTO.ConditionTypeEnum.USER, conditionValue);
        assertInvocationEventuallyBlocked("USER condition on " + conditionValue);
        deleteBlockingCondition(conditionId);
        assertInvocationEventuallyAllowed("USER condition on " + conditionValue);
    }

    @Test(groups = {"wso2.am"}, description = "An IP deny policy blocks invocations coming from that IP",
            dependsOnMethods = "testUserBlockingConditionIsEnforced")
    public void testIpBlockingConditionIsEnforced() throws Exception {

        Map<String, Object> conditionValue = new LinkedHashMap<>();
        conditionValue.put("invert", false);
        conditionValue.put("fixedIp", CLIENT_IP);
        String conditionId = addBlockingCondition(BlockingConditionDTO.ConditionTypeEnum.IP, conditionValue);
        assertInvocationEventuallyBlocked("IP condition on " + CLIENT_IP);
        deleteBlockingCondition(conditionId);
        assertInvocationEventuallyAllowed("IP condition on " + CLIENT_IP);
    }

    @Test(groups = {"wso2.am"}, description = "An IP range deny policy blocks invocations from an IP in that range",
            dependsOnMethods = "testIpBlockingConditionIsEnforced")
    public void testIpRangeBlockingConditionIsEnforced() throws Exception {

        // The gateway compares the client IP strictly inside the range, so the bounds sit either side of it.
        Map<String, Object> conditionValue = new LinkedHashMap<>();
        conditionValue.put("invert", false);
        conditionValue.put("startingIp", "10.100.7.1");
        conditionValue.put("endingIp", "10.100.7.200");
        String conditionId = addBlockingCondition(BlockingConditionDTO.ConditionTypeEnum.IPRANGE, conditionValue);
        assertInvocationEventuallyBlocked("IPRANGE condition covering " + CLIENT_IP);
        deleteBlockingCondition(conditionId);
        assertInvocationEventuallyAllowed("IPRANGE condition covering " + CLIENT_IP);
    }

    private String addBlockingCondition(BlockingConditionDTO.ConditionTypeEnum conditionType, Object conditionValue)
            throws Exception {

        BlockingConditionDTO blockingConditionDTO = new BlockingConditionDTO();
        blockingConditionDTO.setConditionStatus(true);
        blockingConditionDTO.setConditionType(conditionType);
        blockingConditionDTO.setConditionValue(conditionValue);

        ApiResponse<BlockingConditionDTO> addedPolicy = restAPIAdmin.addDenyThrottlingPolicy(blockingConditionDTO);
        Assert.assertEquals(addedPolicy.getStatusCode(), HttpStatus.SC_CREATED,
                "Could not create the " + conditionType + " deny policy");
        String conditionId = addedPolicy.getData().getConditionId();
        Assert.assertNotNull(conditionId, "The created " + conditionType + " deny policy has no condition id");
        addedConditionIds.add(conditionId);
        return conditionId;
    }

    private void deleteBlockingCondition(String conditionId) throws Exception {

        restAPIAdmin.deleteDenyThrottlingPolicy(conditionId);
        addedConditionIds.remove(conditionId);
    }

    /**
     * Blocking conditions reach the gateway over JMS, so the transition is not instant. Polls until the gateway
     * answers 403, then asserts the payload carries the blocked error code.
     */
    private void assertInvocationEventuallyBlocked(String description) throws Exception {

        HttpResponse response = pollUntilResponseCode(HTTP_RESPONSE_CODE_FORBIDDEN);
        Assert.assertEquals(response.getResponseCode(), HTTP_RESPONSE_CODE_FORBIDDEN,
                "The gateway did not block the invocation for " + description + ". Last response: "
                        + response.getResponseCode() + " " + response.getData());
        Assert.assertTrue(response.getData().contains(BLOCKED_ERROR_CODE),
                "The blocked response for " + description + " did not carry error code " + BLOCKED_ERROR_CODE
                        + ". Response: " + response.getData());
    }

    private void assertInvocationEventuallyAllowed(String description) throws Exception {

        HttpResponse response = pollUntilResponseCode(HTTP_RESPONSE_CODE_OK);
        Assert.assertEquals(response.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "The gateway kept blocking the invocation after the " + description
                        + " was deleted. Last response: " + response.getResponseCode() + " " + response.getData());
    }

    private HttpResponse pollUntilResponseCode(int expectedResponseCode) throws Exception {

        HttpResponse response = null;
        for (int attempt = 0; attempt < POLL_ATTEMPTS; attempt++) {
            response = HttpRequestUtil.doGet(apiInvocationUrl, apiInvocationRequestHeaders);
            if (response.getResponseCode() == expectedResponseCode) {
                return response;
            }
            Thread.sleep(POLL_INTERVAL_MILLIS);
        }
        return response;
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {

        for (String conditionId : new ArrayList<>(addedConditionIds)) {
            try {
                restAPIAdmin.deleteDenyThrottlingPolicy(conditionId);
            } catch (Exception e) {
                log.warn("Could not remove the leftover deny policy " + conditionId, e);
            }
        }
        addedConditionIds.clear();
        restAPIStore.deleteApplication(applicationId);
        undeployAndDeleteAPIRevisionsUsingRest(apiId, restAPIPublisher);
        restAPIPublisher.deleteAPI(apiId);
    }
}
