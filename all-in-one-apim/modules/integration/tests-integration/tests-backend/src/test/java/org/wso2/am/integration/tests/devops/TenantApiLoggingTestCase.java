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

package org.wso2.am.integration.tests.devops;

import org.apache.commons.codec.binary.Base64;
import org.apache.http.HttpStatus;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Covers the per API log level operations of the devops REST API ({@code /api/am/devops/v0/tenant-logs}) when the
 * super tenant administrator acts on the tenant named in the path.
 * <p>
 * The tenant segment of the path is the organization the log level is stored against
 * ({@code AM_API.ORGANIZATION}), and the caller is the super tenant administrator in both user modes. The super
 * tenant run therefore pins the same organization case and the tenant run pins the documented cross organization
 * case, which is the one that stays available once that path segment is bound to the caller, because the super
 * tenant administrator holds {@code /permission/protected}.
 * <p>
 * There is deliberately no assertion with a tenant administrator as the caller. Every operation of this API is
 * gated on {@code /permission/protected/configure/logging} in {@code APILoggingImpl}, which is a super tenant
 * permission, so a tenant administrator is refused the API outright on the current product regardless of which
 * tenant it names. A tenant caller managing its own tenant's log levels is not a flow that exists today.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class TenantApiLoggingTestCase extends APIManagerLifecycleBaseTest {

    private static final String DEVOPS_TENANT_LOGS_PATH = "api/am/devops/v0/tenant-logs/";
    private static final String LOG_LEVEL_FULL_PAYLOAD = "{ \"logLevel\": \"FULL\" }";
    private static final String LOG_LEVEL_OFF_PAYLOAD = "{ \"logLevel\": \"OFF\" }";
    private static final String API_NAME = "TenantApiLoggingTestAPI";
    private static final String API_CONTEXT = "tenantApiLoggingTest";
    private static final String API_VERSION = "1.0.0";
    private static final String BACKEND_END_POINT_POSTFIX = "am/sample/pizzashack/v1/api";

    private String apiId;
    private String contextTenantDomain;
    private Map<String, String> superAdminHeader;

    @Factory(dataProvider = "userModeDataProvider")
    public TenantApiLoggingTestCase(TestUserMode userMode) {

        this.userMode = userMode;
    }

    @DataProvider
    public static Object[][] userModeDataProvider() {

        return new Object[][]{new Object[]{TestUserMode.SUPER_TENANT_ADMIN},
                new Object[]{TestUserMode.TENANT_ADMIN},
        };
    }

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {

        super.init(userMode);
        contextTenantDomain = keyManagerContext.getContextTenant().getDomain();
        superAdminHeader = buildBasicAuthHeader(APIMIntegrationConstants.ADMIN_USERNAME,
                APIMIntegrationConstants.ADMIN_PASSWORD);

        // The API is created by the publisher client of the context user, so it belongs to carbon.super in the
        // super tenant run and to the framework tenant in the tenant run. The devops calls below always come from
        // the super tenant administrator, which makes the tenant run the cross organization case.
        String apiEndPointUrl = gatewayUrlsWrk.getWebAppURLHttp() + BACKEND_END_POINT_POSTFIX;
        APIRequest apiRequest = new APIRequest(API_NAME, API_CONTEXT, new URL(apiEndPointUrl));
        apiRequest.setVersion(API_VERSION);
        apiRequest.setProvider(user.getUserName());
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiId = createAndPublishAPIUsingRest(apiRequest, restAPIPublisher, false);
    }

    @Test(groups = {"wso2.am"}, description = "The super tenant administrator can set and read the per API log level "
            + "of an API that belongs to the organization named in the path")
    public void testSuperTenantAdminSetsApiLogLevel() throws Exception {

        HttpResponse putResponse = HTTPSClientUtils.doPut(buildApiLogPath(contextTenantDomain, apiId),
                superAdminHeader, LOG_LEVEL_FULL_PAYLOAD);
        Assert.assertEquals(putResponse.getResponseCode(), HttpStatus.SC_OK,
                "The super tenant administrator cannot set the log level of an API of " + contextTenantDomain
                        + ". Response : " + putResponse.getData());

        HttpResponse fullListResponse = HTTPSClientUtils.doGet(buildApiListPath(contextTenantDomain, "full"),
                superAdminHeader);
        Assert.assertEquals(fullListResponse.getResponseCode(), HttpStatus.SC_OK,
                "The super tenant administrator cannot list the APIs of " + contextTenantDomain
                        + " with log level full. Response : " + fullListResponse.getData());
        Assert.assertTrue(fullListResponse.getData().contains(apiId),
                "The API " + apiId + " is not listed with log level full for " + contextTenantDomain + ". Response : "
                        + fullListResponse.getData());

        HttpResponse readBackResponse = HTTPSClientUtils.doGet(buildApiLogPath(contextTenantDomain, apiId),
                superAdminHeader);
        Assert.assertEquals(readBackResponse.getResponseCode(), HttpStatus.SC_OK,
                "The super tenant administrator cannot read back the log level of the API. Response : "
                        + readBackResponse.getData());
        Assert.assertTrue(readBackResponse.getData().contains("FULL"),
                "The log level read back for the API is not FULL. Response : " + readBackResponse.getData());
    }

    @Test(groups = {"wso2.am"}, description = "Turning the per API log level off removes the API from the full log "
            + "level listing of the organization named in the path",
            dependsOnMethods = "testSuperTenantAdminSetsApiLogLevel")
    public void testSuperTenantAdminTurnsApiLogLevelOff() throws Exception {

        // This also leaves the API at the product default, so the log level of this API does not leak into the
        // exact list assertions that APILoggingTest makes on the same devops resource.
        HttpResponse putResponse = HTTPSClientUtils.doPut(buildApiLogPath(contextTenantDomain, apiId),
                superAdminHeader, LOG_LEVEL_OFF_PAYLOAD);
        Assert.assertEquals(putResponse.getResponseCode(), HttpStatus.SC_OK,
                "The super tenant administrator cannot turn the log level of an API of " + contextTenantDomain
                        + " off. Response : " + putResponse.getData());

        HttpResponse fullListResponse = HTTPSClientUtils.doGet(buildApiListPath(contextTenantDomain, "full"),
                superAdminHeader);
        Assert.assertEquals(fullListResponse.getResponseCode(), HttpStatus.SC_OK,
                "The super tenant administrator cannot list the APIs of " + contextTenantDomain
                        + " with log level full. Response : " + fullListResponse.getData());
        Assert.assertFalse(fullListResponse.getData().contains(apiId),
                "The API " + apiId + " is still listed with log level full after it was turned off. Response : "
                        + fullListResponse.getData());
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {

        if (apiId != null) {
            undeployAndDeleteAPIRevisionsUsingRest(apiId, restAPIPublisher);
            restAPIPublisher.deleteAPI(apiId);
        }
        super.cleanUp();
    }

    /**
     * Build the devops path of a single API log level resource.
     *
     * @param tenantDomain tenant segment of the path
     * @param apiUuid      API UUID
     * @return the absolute URL
     */
    private String buildApiLogPath(String tenantDomain, String apiUuid) {

        return getStoreURLHttps() + DEVOPS_TENANT_LOGS_PATH + tenantDomain + "/apis/" + apiUuid;
    }

    /**
     * Build the devops path that lists the APIs of a tenant filtered by log level.
     *
     * @param tenantDomain tenant segment of the path
     * @param logLevel     log level filter
     * @return the absolute URL
     */
    private String buildApiListPath(String tenantDomain, String logLevel) {

        return getStoreURLHttps() + DEVOPS_TENANT_LOGS_PATH + tenantDomain + "/apis?log-level=" + logLevel;
    }

    /**
     * Build the Basic authorization and content type headers of a caller.
     *
     * @param username user name, tenant qualified for a tenant caller
     * @param password password
     * @return the header map
     */
    private Map<String, String> buildBasicAuthHeader(String username, String password) {

        Map<String, String> header = new HashMap<>();
        byte[] encoded = Base64.encodeBase64((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        header.put("Authorization", "Basic " + new String(encoded, StandardCharsets.UTF_8));
        header.put("Content-Type", "application/json");
        return header;
    }
}
