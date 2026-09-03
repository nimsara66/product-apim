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

package org.wso2.am.integration.tests.token;

import org.apache.commons.codec.binary.Base64;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.http.NameValuePair;
import org.apache.http.message.BasicNameValuePair;
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;
import org.wso2.carbon.base.MultitenantConstants;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Regression guard for the legitimate token introspection / userinfo flows that the tenant isolation changes in
 * identity-inbound-auth-oauth#2555 (TokenValidationHandler cross tenant gate) and product-apim#3911
 * (oauth.introspect.allow_cross_tenant = false) could close.
 * <p>
 * The portal login path is the reason this matters. Every publisher / devportal / admin login goes through
 * {@code services/login/introspect.jsp} (see apim-apps portals, AuthManager.jsx -> services/auth/introspect), which
 * POSTs to the *un-prefixed* {@code /oauth2/introspect} with the super tenant admin's basic credentials, and GETs the
 * un-prefixed {@code /oauth2/userinfo} with the logged in user's bearer token. For a tenant user that is a cross
 * tenant call, so if the gate closes it, tenant users can no longer log in to any portal.
 * <p>
 * Everything asserted here must hold both before and after those PRs. The security negative (a tenant admin
 * introspecting a super tenant user's token must answer active:false) is deliberately NOT asserted here: it changes
 * with the PRs and belongs with them.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class CrossTenantIntrospectionTestCase extends APIMIntegrationBaseTest {

    private static final Log log = LogFactory.getLog(CrossTenantIntrospectionTestCase.class);

    private static final String APPLICATION_NAME = "CrossTenantIntrospectionTestApp";
    private static final String SUPER_TENANT_ADMIN_USERNAME = "admin";
    private static final String SUPER_TENANT_ADMIN_PASSWORD = "admin";

    private String applicationId;
    private String userAccessToken;

    @Factory(dataProvider = "userModeDataProvider")
    public CrossTenantIntrospectionTestCase(TestUserMode userMode) {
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

        HttpResponse applicationResponse = restAPIStore.createApplication(APPLICATION_NAME,
                "Application used to obtain a password grant token of the context tenant user",
                APIMIntegrationConstants.APPLICATION_TIER.DEFAULT_APP_POLICY_FIFTY_REQ_PER_MIN,
                ApplicationDTO.TokenTypeEnum.OAUTH);
        applicationId = applicationResponse.getData();

        ArrayList<String> grantTypes = new ArrayList<>();
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.PASSWORD);
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.CLIENT_CREDENTIAL);
        ApplicationKeyDTO applicationKeyDTO = restAPIStore.generateKeys(applicationId, "3600", null,
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, null, grantTypes);

        // Password grant for the context user. In tenant mode the username is admin@wso2.com and the token endpoint is
        // the un-prefixed one, exactly as OpenIDTokenAPITestCase and TokenAPITestCase obtain it.
        String requestBody = "grant_type=password&username=" + user.getUserName() + "&password=" + user.getPassword()
                + "&scope=openid";
        URL tokenEndpointURL = new URL(keyManagerHTTPSURL + "oauth2/token");
        JSONObject tokenResponse = new JSONObject(restAPIStore.generateUserAccessKey(
                applicationKeyDTO.getConsumerKey(), applicationKeyDTO.getConsumerSecret(), requestBody,
                tokenEndpointURL).getData());
        userAccessToken = tokenResponse.getString("access_token");
        Assert.assertFalse(userAccessToken.isEmpty(), "Password grant token of " + user.getUserName() + " is empty");
    }

    /**
     * The exact call services/login/introspect.jsp makes on every portal login: the un-prefixed
     * /oauth2/introspect with the super tenant admin's basic credentials. In tenant mode the token belongs to
     * admin@wso2.com while the request is served in the carbon.super context, so this is the cross tenant
     * introspection that #2555 / #3911 gate.
     */
    @Test(groups = {"wso2.am"}, description = "Introspect a tenant user token on the un-prefixed introspection "
            + "endpoint as the super tenant admin, the way the portal login JSP does")
    public void testIntrospectOnUnPrefixedEndpointAsSuperTenantAdmin() throws Exception {
        JSONObject introspectionResponse = introspect(keyManagerHTTPSURL + "oauth2/introspect",
                SUPER_TENANT_ADMIN_USERNAME, SUPER_TENANT_ADMIN_PASSWORD, userAccessToken);

        Assert.assertTrue(introspectionResponse.getBoolean("active"),
                "The un-prefixed introspection endpoint reported the token of " + user.getUserName()
                        + " as inactive. Portal login for this tenant is broken.");
        // introspect.jsp reads the username out of this response and treats a missing username as an invalid token.
        Assert.assertTrue(introspectionResponse.has("username"),
                "Introspection response carries no username claim, which the portal login JSP requires");
        String username = introspectionResponse.getString("username");
        Assert.assertTrue(username.toLowerCase().contains(user.getUserNameWithoutDomain().toLowerCase()),
                "Introspection response username '" + username + "' does not refer to the context user "
                        + user.getUserName());
    }

    /**
     * The tenant-routed introspection endpoint, which is what the gateway's key manager client uses
     * (AMDefaultKeyManagerImpl builds /t/&lt;tenant&gt;/oauth2/introspect). Same tenant on both sides, so it must keep
     * working regardless of the cross tenant flag.
     */
    @Test(groups = {"wso2.am"}, description = "Introspect a tenant user token on the tenant-routed introspection "
            + "endpoint as the tenant admin", dependsOnMethods = "testIntrospectOnUnPrefixedEndpointAsSuperTenantAdmin")
    public void testIntrospectOnTenantRoutedEndpointAsTenantAdmin() throws Exception {
        if (MultitenantConstants.SUPER_TENANT_DOMAIN_NAME.equals(user.getUserDomain())) {
            return;
        }
        JSONObject introspectionResponse = introspect(
                keyManagerHTTPSURL + "t/" + user.getUserDomain() + "/oauth2/introspect",
                user.getUserName(), user.getPassword(), userAccessToken);
        Assert.assertTrue(introspectionResponse.getBoolean("active"),
                "The tenant-routed introspection endpoint reported the token of " + user.getUserName()
                        + " as inactive");
    }

    /**
     * /oauth2/userinfo on the un-prefixed path. UserInfoISAccessTokenValidator calls
     * OAuth2TokenValidationService.validate, which is the method #2555 gates, so a tenant user's token presented to
     * the un-prefixed userinfo endpoint is a cross tenant validation even though the caller is the token holder.
     * This is also what services/login/introspect.jsp calls before it introspects.
     */
    @Test(groups = {"wso2.am"}, description = "Call the un-prefixed userinfo endpoint with a tenant user token",
            dependsOnMethods = "testIntrospectOnTenantRoutedEndpointAsTenantAdmin")
    public void testUserInfoOnUnPrefixedEndpoint() throws Exception {
        JSONObject userInfoResponse = userInfo(keyManagerHTTPSURL + "oauth2/userinfo?schema=openid");
        // The OIDC subject identifier format depends on the service provider configuration, so only its presence is
        // asserted here. The binding to the context user is asserted on the introspection response above, which
        // carries the fully qualified username.
        Assert.assertTrue(userInfoResponse.has("sub"), "Userinfo response carries no sub claim");
        Assert.assertFalse(userInfoResponse.getString("sub").isEmpty(), "Userinfo response sub claim is empty");
    }

    @Test(groups = {"wso2.am"}, description = "Call the tenant-routed userinfo endpoint with a tenant user token",
            dependsOnMethods = "testUserInfoOnUnPrefixedEndpoint")
    public void testUserInfoOnTenantRoutedEndpoint() throws Exception {
        if (MultitenantConstants.SUPER_TENANT_DOMAIN_NAME.equals(user.getUserDomain())) {
            return;
        }
        JSONObject userInfoResponse = userInfo(
                keyManagerHTTPSURL + "t/" + user.getUserDomain() + "/oauth2/userinfo?schema=openid");
        Assert.assertTrue(userInfoResponse.has("sub"), "Userinfo response carries no sub claim");
    }

    private JSONObject introspect(String introspectionUrl, String basicAuthUser, String basicAuthPassword,
                                  String token) throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Basic " + Base64.encodeBase64String(
                (basicAuthUser + ":" + basicAuthPassword).getBytes(StandardCharsets.UTF_8)));
        List<NameValuePair> parameters = Collections.<NameValuePair>singletonList(
                new BasicNameValuePair("token", token));
        HttpResponse response = HTTPSClientUtils.doPost(introspectionUrl, headers, parameters);
        log.info("Introspection response from " + introspectionUrl + " : " + response.getData());
        Assert.assertEquals(response.getResponseCode(), 200,
                "Unexpected status code from " + introspectionUrl + " : " + response.getData());
        return new JSONObject(response.getData());
    }

    private JSONObject userInfo(String userInfoUrl) throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + userAccessToken);
        HttpResponse response = HTTPSClientUtils.doGet(userInfoUrl, headers);
        log.info("Userinfo response from " + userInfoUrl + " : " + response.getData());
        Assert.assertEquals(response.getResponseCode(), 200,
                "Unexpected status code from " + userInfoUrl + " : " + response.getData());
        return new JSONObject(response.getData());
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {
        if (applicationId != null) {
            restAPIStore.deleteApplication(applicationId);
        }
    }
}
