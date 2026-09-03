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

package org.wso2.am.integration.tests.other;

import org.apache.commons.codec.binary.Base64;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;
import org.wso2.carbon.base.MultitenantConstants;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Regression guard for the devportal self sign-up username availability check, gap G5 of the identity tenant
 * isolation review.
 * <p>
 * identity-governance#951 changes ValidateUsernameApiServiceImpl so that the tenant is resolved from the request URL
 * (TenantNameFromContext, populated by TenantContextRewriteValve for /t/&lt;tenant&gt;/api/identity/user/v1.0/...)
 * instead of from the tenantdomain property in the request body. The shipped devportal sign-up path is the account
 * recovery webapp calling SelfRegistrationMgtClient.checkUsernameValidityStatus, which routes through the tenant
 * prefixed URL, so it should survive the change. This test pins that flow, using the same URL shape and the same
 * property keys that SelfRegistrationMgtClient builds (they are lower case: skipsignupenablecheck, tenantdomain).
 * <p>
 * The un-prefixed-URL-with-the-tenant-only-in-the-body variant is deliberately not asserted: it answers from the
 * tenant in the body today and from carbon.super after #951, so it belongs with that PR.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class SelfRegistrationUsernameValidationTestCase extends APIMIntegrationBaseTest {

    private static final Log log = LogFactory.getLog(SelfRegistrationUsernameValidationTestCase.class);

    private static final String VALIDATE_USERNAME_PATH = "api/identity/user/v1.0/validate-username";
    private static final String CANDIDATE_USERNAME = "selfregguarduser";
    private static final String CANDIDATE_PASSWORD = "Selfreg@1234";
    private static final int CODE_AVAILABLE = 60000;
    private static final String CODE_ALREADY_TAKEN = "60002";

    private String validateUsernameUrl;
    private boolean userCreated;

    @Factory(dataProvider = "userModeDataProvider")
    public SelfRegistrationUsernameValidationTestCase(TestUserMode userMode) {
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

        // The account recovery webapp builds the base path this way: IdentityManagementEndpointUtil.getBasePath
        // prefixes /t/<tenant> for every non super tenant and leaves the super tenant path un-prefixed.
        if (MultitenantConstants.SUPER_TENANT_DOMAIN_NAME.equals(user.getUserDomain())) {
            validateUsernameUrl = keyManagerHTTPSURL + VALIDATE_USERNAME_PATH;
        } else {
            validateUsernameUrl = keyManagerHTTPSURL + "t/" + user.getUserDomain() + "/" + VALIDATE_USERNAME_PATH;
        }

        // Leftovers from an interrupted run would make the availability assertion fail.
        try {
            userManagementClient.deleteUser(CANDIDATE_USERNAME);
        } catch (Exception ignored) {
            // The user does not exist, which is the expected state.
        }
    }

    @Test(groups = {"wso2.am"}, description = "An unused username is reported as available for self registration on "
            + "the tenant routed validate-username endpoint")
    public void testUnusedUsernameIsAvailable() throws Exception {
        HttpResponse response = validateUsername(CANDIDATE_USERNAME);
        Assert.assertEquals(response.getResponseCode(), 200,
                "validate-username did not report the unused username as available : " + response.getData());
        JSONObject body = new JSONObject(response.getData());
        Assert.assertEquals(body.getInt("statusCode"), CODE_AVAILABLE,
                "Unexpected status code for an unused username : " + response.getData());
    }

    @Test(groups = {"wso2.am"}, description = "An existing username of the context tenant is reported as taken, which "
            + "proves the request was answered from the context tenant's user store",
            dependsOnMethods = "testUnusedUsernameIsAvailable")
    public void testExistingUsernameIsReportedAsTaken() throws Exception {
        userManagementClient.addUser(CANDIDATE_USERNAME, CANDIDATE_PASSWORD, new String[]{}, null);
        userCreated = true;

        HttpResponse response = validateUsername(CANDIDATE_USERNAME);
        // The endpoint answers "already taken" with HTTP 400 and an ErrorDTO carrying the code, not with 200.
        Assert.assertEquals(response.getResponseCode(), 400,
                "validate-username did not reject the existing username : " + response.getData());
        JSONObject body = new JSONObject(response.getData());
        Assert.assertEquals(body.getString("code"), CODE_ALREADY_TAKEN,
                "validate-username answered for the wrong tenant. Expected " + CODE_ALREADY_TAKEN + " for "
                        + CANDIDATE_USERNAME + " in " + user.getUserDomain() + " but got : " + response.getData());
    }

    /**
     * Posts exactly the payload SelfRegistrationMgtClient.checkUsernameValidityStatus builds. The
     * /api/identity(.*) context is on the unauthenticated allow list (resource.access_control, secure = false), so
     * the call is made anonymously first; the context tenant admin's basic credentials are used as a fallback in case
     * a deployment secures the resource.
     */
    private HttpResponse validateUsername(String username) throws Exception {
        String payload = new JSONObject()
                .put("username", username)
                .put("properties", new org.json.JSONArray()
                        .put(new JSONObject().put("key", "skipsignupenablecheck").put("value", "true"))
                        .put(new JSONObject().put("key", "tenantdomain").put("value", user.getUserDomain())))
                .toString();

        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        HttpResponse response = HTTPSClientUtils.doPost(validateUsernameUrl, headers, payload);
        if (response.getResponseCode() == 401) {
            headers.put("Authorization", "Basic " + Base64.encodeBase64String(
                    (user.getUserName() + ":" + user.getPassword()).getBytes(StandardCharsets.UTF_8)));
            response = HTTPSClientUtils.doPost(validateUsernameUrl, headers, payload);
        }
        log.info("validate-username response from " + validateUsernameUrl + " for " + username + " : "
                + response.getResponseCode() + " " + response.getData());
        return response;
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {
        if (userCreated) {
            userManagementClient.deleteUser(CANDIDATE_USERNAME);
        }
    }
}
