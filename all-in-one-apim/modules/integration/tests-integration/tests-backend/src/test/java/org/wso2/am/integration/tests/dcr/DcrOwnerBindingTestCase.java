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

package org.wso2.am.integration.tests.dcr;

import org.apache.commons.codec.binary.Base64;
import org.apache.http.HttpStatus;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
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
 * Covers dynamic client registration when the super tenant administrator registers an application on behalf of an
 * owner who lives in another tenant.
 * <p>
 * That is the only registration branch where the caller and the owner differ and the call is still granted, and it is
 * the branch that narrows when the super administrator check stops accepting a tenant qualified user name whose bare
 * part happens to be the tenant administrator's. Self registration, which the whole integration framework relies on,
 * short circuits before that check and is therefore already covered by every REST client this suite builds. The
 * tenant administrator claiming the super tenant owner is not asserted here, because that is the behaviour the check
 * changes.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class DcrOwnerBindingTestCase extends APIManagerLifecycleBaseTest {

    private static final String TENANT_DOMAIN = "dcrowner.com";
    private static final String TENANT_ADMIN = "dcrOwnerAdmin";
    private static final String TENANT_ADMIN_PASSWORD = "wso2carbon";
    private static final String DCR_ENDPOINT_POSTFIX = "client-registration/v0.17/register";
    private static final String CLIENT_NAME = "DcrOwnerBindingTestApp";

    private String dcrEndpoint;
    private Map<String, String> superAdminHeader;
    private String registeredClientId;

    @Factory(dataProvider = "userModeDataProvider")
    public DcrOwnerBindingTestCase(TestUserMode userMode) {

        this.userMode = userMode;
    }

    @DataProvider
    public static Object[][] userModeDataProvider() {

        return new Object[][]{new Object[]{TestUserMode.SUPER_TENANT_ADMIN},
        };
    }

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {

        super.init();
        dcrEndpoint = keyManagerHTTPSURL + DCR_ENDPOINT_POSTFIX;

        byte[] encoded = Base64.encodeBase64((APIMIntegrationConstants.ADMIN_USERNAME + ":"
                + APIMIntegrationConstants.ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));
        superAdminHeader = new HashMap<>();
        superAdminHeader.put("Authorization", "Basic " + new String(encoded, StandardCharsets.UTF_8));
        superAdminHeader.put("Content-Type", "application/json");

        tenantManagementServiceClient.addTenant(TENANT_DOMAIN, TENANT_ADMIN_PASSWORD, TENANT_ADMIN, "demo");
    }

    @Test(groups = {"wso2.am"}, description = "The super tenant administrator can register an OAuth application whose "
            + "owner belongs to another tenant")
    public void testSuperTenantAdminRegistersApplicationForTenantOwner() throws Exception {

        JSONObject payload = new JSONObject();
        payload.put("callbackUrl", "https://localhost/callback");
        payload.put("clientName", CLIENT_NAME);
        payload.put("tokenScope", "Production");
        payload.put("grantType", "password refresh_token");
        payload.put("saasApp", true);
        payload.put("owner", TENANT_ADMIN.concat("@").concat(TENANT_DOMAIN));

        HttpResponse response = HTTPSClientUtils.doPost(new URL(dcrEndpoint), superAdminHeader, payload.toString());
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_OK,
                "The super tenant administrator cannot register an application owned by " + TENANT_ADMIN + "@"
                        + TENANT_DOMAIN + ". Response : " + response.getData());

        JSONObject registration = new JSONObject(response.getData());
        registeredClientId = registration.optString("clientId", null);
        Assert.assertNotNull(registeredClientId, "The registration response carries no clientId. Response : "
                + response.getData());
        Assert.assertFalse(registeredClientId.isEmpty(), "The registration response carries an empty clientId");
        String clientSecret = registration.optString("clientSecret", null);
        Assert.assertNotNull(clientSecret, "The registration response carries no clientSecret");
        Assert.assertFalse(clientSecret.isEmpty(), "The registration response carries an empty clientSecret");
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {

        if (registeredClientId != null) {
            CloseableHttpClient httpClient = HTTPSClientUtils.getHttpsClient();
            HttpDelete delete = new HttpDelete(dcrEndpoint + "/" + registeredClientId);
            for (Map.Entry<String, String> header : superAdminHeader.entrySet()) {
                delete.addHeader(header.getKey(), header.getValue());
            }
            try (CloseableHttpResponse deleteResponse = httpClient.execute(delete)) {
                if (deleteResponse.getEntity() != null) {
                    EntityUtils.consumeQuietly(deleteResponse.getEntity());
                }
            }
        }
        tenantManagementServiceClient.deleteTenant(TENANT_DOMAIN);
        super.cleanUp();
    }
}
