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

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Regression guard for opaque (reference) access token handling when the token owner is a tenant user, gap G3 of the
 * identity tenant isolation review.
 * <p>
 * This class runs with [oauth.token_persistence] enable = true, applied by
 * {@link org.wso2.am.integration.tests.token.TokenPersistenceTestSuite}, which must be the first class of the
 * enclosing testng &lt;test&gt; block. That configuration also sets enable_jwt_for_portals = false, so the tokens the
 * publisher and devportal REST clients obtain for the context user through DCR plus a password grant are opaque.
 * APIM therefore authenticates them with OAuthOpaqueAuthenticatorImpl, which calls
 * OAuth2TokenValidationService.findOAuthConsumerIfTokenIsValid.
 * <p>
 * The point of the test: the generated REST clients address the un-prefixed /api/am/... paths even in tenant mode, and
 * OAuthOpaqueAuthenticatorImpl sets the CarbonContext tenant only <i>after</i> validation. So a tenant user's opaque
 * token is validated in the carbon.super context. That is precisely the cross tenant case that
 * identity-inbound-auth-oauth#2555 gates in findOAuthConsumerIfTokenIsValid, together with product-apim#3911 flipping
 * oauth.introspect.allow_cross_tenant to false. Everything asserted here works on the current product and must keep
 * working.
 * <p>
 * Scope limit: this class exercises opaque <i>user</i> tokens only, not opaque application tokens, because a devportal
 * application cannot be of the OAUTH (reference) token type on 4.7.0 through the REST API.
 * ApplicationsApiServiceImpl.applicationsPost overwrites whatever token type the body carries with JWT ("we do not
 * honor tokenType sent in the body"), and a follow up PUT is refused with "Cannot change application token type from
 * JWT to OAUTH". Gateway invocation with an opaque application token is therefore not testable here. It is also the
 * less interesting half: the gateway validates application tokens through the tenant routed
 * /t/&lt;tenant&gt;/oauth2/introspect endpoint, which is a same tenant call that the PRs do not gate.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class OpaqueTokenTenantRestApiTestCase extends APIMIntegrationBaseTest {

    private static final Log log = LogFactory.getLog(OpaqueTokenTenantRestApiTestCase.class);

    private static final String SUPER_TENANT_ADMIN_USERNAME = "admin";
    private static final String SUPER_TENANT_ADMIN_PASSWORD = "admin";

    @Factory(dataProvider = "userModeDataProvider")
    public OpaqueTokenTenantRestApiTestCase(TestUserMode userMode) {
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
        // super.init builds the publisher and devportal REST clients, and each of them obtains a password grant token
        // for the context user against the un-prefixed token endpoint. Those tokens are the subject of this class.
        super.init(userMode);
    }

    /**
     * Without this the rest of the class is vacuous: if the tokens are JWTs, OAuthAuthenticationInterceptor routes
     * them to the JWT authenticator and OAuthOpaqueAuthenticatorImpl is never reached.
     */
    @Test(groups = {"wso2.am"}, description = "The tokens under test must be opaque, otherwise the token persistence "
            + "configuration was not applied and this class proves nothing")
    public void testTokensAreOpaque() {
        assertOpaque(restAPIPublisher.accessToken, "publisher REST API token");
        assertOpaque(restAPIStore.getAccessToken(), "devportal REST API token");
    }

    /**
     * The publisher and devportal REST APIs authenticated with the context user's opaque password grant token, on the
     * un-prefixed paths the generated clients use. In tenant mode the token owner is admin@wso2.com while the request
     * is validated in the carbon.super context.
     */
    @Test(groups = {"wso2.am"}, description = "Publisher and devportal REST APIs accept the context user's opaque "
            + "token on the un-prefixed paths", dependsOnMethods = "testTokensAreOpaque")
    public void testRestApisAcceptOpaqueTokenOfContextUser() throws Exception {
        Map<String, String> publisherHeaders = new HashMap<>();
        publisherHeaders.put("Authorization", "Bearer " + restAPIPublisher.accessToken);
        HttpResponse publisherResponse = HTTPSClientUtils.doGet(publisherURLHttps + "api/am/publisher/v4/apis",
                publisherHeaders);
        Assert.assertEquals(publisherResponse.getResponseCode(), 200,
                "Publisher REST API rejected the opaque token of " + user.getUserName() + " : "
                        + publisherResponse.getData());

        Map<String, String> storeHeaders = new HashMap<>();
        storeHeaders.put("Authorization", "Bearer " + restAPIStore.getAccessToken());
        HttpResponse storeResponse = HTTPSClientUtils.doGet(storeURLHttps + "api/am/devportal/v3/apis", storeHeaders);
        Assert.assertEquals(storeResponse.getResponseCode(), 200,
                "DevPortal REST API rejected the opaque token of " + user.getUserName() + " : "
                        + storeResponse.getData());
    }

    /**
     * Introspection of the opaque token on the un-prefixed endpoint with the super tenant admin's credentials, the
     * call services/login/introspect.jsp makes on every portal login.
     */
    @Test(groups = {"wso2.am"}, description = "Introspect an opaque token of the context tenant on the un-prefixed "
            + "endpoint", dependsOnMethods = "testRestApisAcceptOpaqueTokenOfContextUser")
    public void testIntrospectOpaqueTokenOnUnPrefixedEndpoint() throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Basic " + Base64.encodeBase64String(
                (SUPER_TENANT_ADMIN_USERNAME + ":" + SUPER_TENANT_ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8)));
        List<NameValuePair> parameters = Collections.<NameValuePair>singletonList(
                new BasicNameValuePair("token", restAPIStore.getAccessToken()));
        HttpResponse response = HTTPSClientUtils.doPost(keyManagerHTTPSURL + "oauth2/introspect", headers, parameters);
        log.info("Introspection response for the opaque token of " + user.getUserName() + " : " + response.getData());
        Assert.assertEquals(response.getResponseCode(), 200,
                "Unexpected status code from the introspection endpoint : " + response.getData());

        JSONObject introspectionResponse = new JSONObject(response.getData());
        Assert.assertTrue(introspectionResponse.getBoolean("active"),
                "The un-prefixed introspection endpoint reported the opaque token of " + user.getUserName()
                        + " as inactive");
        Assert.assertTrue(introspectionResponse.has("username"),
                "Introspection response carries no username claim, which the portal login JSP requires");
        String username = introspectionResponse.getString("username");
        Assert.assertTrue(username.toLowerCase().contains(user.getUserNameWithoutDomain().toLowerCase()),
                "Introspection response username '" + username + "' does not refer to the context user "
                        + user.getUserName());
    }

    /**
     * /oauth2/userinfo on the un-prefixed path with the same opaque token. UserInfoISAccessTokenValidator calls
     * OAuth2TokenValidationService.validate, which lands on the very method #2555 gates, so for a tenant user this is
     * a cross tenant validation even though the caller is the token holder. Both REST clients request the openid
     * scope, so the token is entitled to this endpoint.
     */
    @Test(groups = {"wso2.am"}, description = "Call the un-prefixed userinfo endpoint with the context user's opaque "
            + "token", dependsOnMethods = "testIntrospectOpaqueTokenOnUnPrefixedEndpoint")
    public void testUserInfoWithOpaqueTokenOnUnPrefixedEndpoint() throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + restAPIStore.getAccessToken());
        HttpResponse response = HTTPSClientUtils.doGet(keyManagerHTTPSURL + "oauth2/userinfo?schema=openid", headers);
        log.info("Userinfo response for the opaque token of " + user.getUserName() + " : " + response.getData());
        Assert.assertEquals(response.getResponseCode(), 200,
                "The un-prefixed userinfo endpoint rejected the opaque token of " + user.getUserName() + " : "
                        + response.getData());
    }

    private void assertOpaque(String token, String description) {
        Assert.assertNotNull(token, description + " is null");
        Assert.assertFalse(token.contains("."), "The " + description + " is a JWT (" + token + "). Token persistence "
                + "configuration was not applied, so OAuthOpaqueAuthenticatorImpl is not on the path and this test "
                + "would prove nothing. Check that TokenPersistenceTestSuite is the first class of this <test> block.");
    }
}
