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

package org.wso2.am.integration.tests.jwt;

import org.apache.commons.codec.binary.Base64;
import org.json.JSONException;
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.internal.api.dto.RevokedEventsDTO;
import org.wso2.am.integration.clients.internal.api.dto.RevokedJWTDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.utils.APIManagerIntegrationTestException;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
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

/**
 * Complements {@link JWTRevocationTestCase}, which only ever runs as the super tenant, by asserting the same
 * revocation flow for a tenant as well, and by additionally asserting that the revocation is published on the
 * internal data API the gateway polls.
 * <p>
 * Nothing else in the suite revokes a token owned by a tenant, so the tenant columns of the revoked JWT store are
 * otherwise unexercised. A regression there fails open: revoked tokens simply keep working, with nothing logged.
 * <p>
 * This class is deliberately self-contained rather than a subclass of {@link JWTRevocationTestCase}, and uses its
 * own API, context and application names so both classes can run in the same suite block.
 */
public class TenantJWTRevocationTestCase extends APIManagerLifecycleBaseTest {

    private static final String APP_NAME = "TenantJWTTokenRevocationTest-Application";
    private static final String API_NAME = "TenantJWTTokenRevocationTestAPI";
    private static final String API_CONTEXT = "tenantJwtTokenRevocationTestAPI";
    private static final String API_VERSION = "1.0.0";
    private static final String API_END_POINT_RESOURCE = "/customers/123";
    private static final String API_RESPONSE_DATA = "<id>123</id><name>John</name></Customer>";
    private static final int REVOCATION_POLL_ATTEMPTS = 20;
    private static final long REVOCATION_POLL_INTERVAL_MILLIS = 3000L;

    private String consumerKey;
    private String consumerSecret;
    private String apiId;
    private String appId;
    private String accessToken;
    private String apiInvocationUrl;
    private Map<String, String> apiInvocationRequestHeaders;

    @Factory(dataProvider = "userModeDataProvider")
    public TenantJWTRevocationTestCase(TestUserMode userMode) {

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

        //Create an Application with TokenType as JWT
        HttpResponse applicationResponse = restAPIStore.createApplication(APP_NAME,
                "Application used to assert JWT revocation reaches the gateway",
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, ApplicationDTO.TokenTypeEnum.JWT);
        appId = applicationResponse.getData();

        //Create, publish and deploy the API, then subscribe the application to it
        String endpointUrl = getGatewayURLHttp() + "jaxrs_basic/services/customers/customerservice";
        APIRequest apiRequest = new APIRequest(API_NAME, API_CONTEXT, new URL(endpointUrl));
        apiRequest.setVersion(API_VERSION);
        apiRequest.setProvider(user.getUserName());
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiRequest.setTier(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiId = createPublishAndSubscribeToAPIUsingRest(apiRequest, restAPIPublisher, restAPIStore, appId,
                APIMIntegrationConstants.API_TIER.UNLIMITED);

        //Generate production access token
        ArrayList<String> grantTypes = new ArrayList<>();
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.CLIENT_CREDENTIAL);
        ApplicationKeyDTO applicationKeyDTO = restAPIStore.generateKeys(appId,
                APIMIntegrationConstants.DEFAULT_TOKEN_VALIDITY_TIME, null,
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, null, grantTypes);
        accessToken = applicationKeyDTO.getToken().getAccessToken();
        consumerKey = applicationKeyDTO.getConsumerKey();
        consumerSecret = applicationKeyDTO.getConsumerSecret();

        // getAPIInvocationURLHttp already carries the /t/<tenant> prefix outside the super tenant.
        apiInvocationUrl = getAPIInvocationURLHttp(API_CONTEXT + "/" + API_VERSION + API_END_POINT_RESOURCE);
        apiInvocationRequestHeaders = new HashMap<>();
        apiInvocationRequestHeaders.put("accept", MediaType.TEXT_XML);
        apiInvocationRequestHeaders.put("Authorization", "Bearer " + accessToken);

        waitForAPIDeploymentSync(user.getUserName(), API_NAME, API_VERSION, APIMIntegrationConstants.IS_API_EXISTS);
    }

    @Test(groups = "wso2.am", description = "revoking a jwt access token stops it working at the gateway")
    public void testJWTTokenRevocation() throws Exception {

        // The token must work before it is revoked, otherwise the assertion after revocation proves nothing.
        HttpResponse invocationResponse = HttpRequestUtil.doGet(apiInvocationUrl, apiInvocationRequestHeaders);
        Assert.assertEquals(invocationResponse.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "Response code mismatched when invoking the API before revocation");
        Assert.assertTrue(invocationResponse.getData().contains(API_RESPONSE_DATA),
                "Response data mismatched when invoking the API before revocation. Response Data:"
                        + invocationResponse.getData());

        //Call the revoke endpoint as the application, authenticating with its consumer key and secret
        Map<String, String> revokeRequestHeaders = new HashMap<>();
        String basicAuthHeader = consumerKey + ":" + consumerSecret;
        byte[] encodedBytes = Base64.encodeBase64(basicAuthHeader.getBytes(StandardCharsets.UTF_8));
        revokeRequestHeaders.put("Authorization", "Basic " + new String(encodedBytes, StandardCharsets.UTF_8));
        URL revokeEndpointURL = new URL(keyManagerHTTPSURL + "oauth2/revoke");
        HttpResponse revokeResponse = HTTPSClientUtils.doPost(revokeEndpointURL, "token=" + accessToken,
                revokeRequestHeaders);
        Assert.assertEquals(revokeResponse.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "Token revocation request failed. Response: " + revokeResponse.getData());

        // The revocation reaches the gateway asynchronously over JMS, so this is a bounded poll rather than a
        // single assertion. A revoked JWT is rejected as an invalid credential, which is a 401 not a 403.
        boolean isTokenValid = true;
        HttpResponse invocationResponseAfterRevoked = null;
        for (int attempt = 0; attempt < REVOCATION_POLL_ATTEMPTS && isTokenValid; attempt++) {
            Thread.sleep(REVOCATION_POLL_INTERVAL_MILLIS);
            invocationResponseAfterRevoked = HttpRequestUtil.doGet(apiInvocationUrl, apiInvocationRequestHeaders);
            int responseCode = invocationResponseAfterRevoked.getResponseCode();
            if (responseCode == HTTP_RESPONSE_CODE_UNAUTHORIZED) {
                isTokenValid = false;
            } else if (responseCode != HTTP_RESPONSE_CODE_OK) {
                throw new APIManagerIntegrationTestException("Unexpected response received when invoking the API. "
                        + "Response received :" + invocationResponseAfterRevoked.getData() + ":"
                        + invocationResponseAfterRevoked.getResponseMessage());
            }
        }

        Assert.assertFalse(isTokenValid, "Access token revocation failed for user mode " + userMode
                + ". API invocation response code is expected to be : " + HTTP_RESPONSE_CODE_UNAUTHORIZED
                + ", but got " + (invocationResponseAfterRevoked == null ? "none"
                : invocationResponseAfterRevoked.getResponseCode()));
    }

    /**
     * The gateway learns about revoked JWTs by polling {@code GET /internal/data/v1/revokedjwt} as the event hub
     * user, which is the super admin. This asserts the revoked token is actually present in that response, so a
     * regression that empties or over-filters the payload fails here instead of silently letting revoked tokens
     * keep working. {@code restAPIInternal} is always built with super tenant credentials, so the expectation is
     * the same in both user modes.
     */
    @Test(groups = "wso2.am", description = "revoked jwt is published on the internal data api the gateway polls",
            dependsOnMethods = "testJWTTokenRevocation")
    public void testRevokedJWTIsVisibleOnInternalDataApi() throws Exception {

        String revokedTokenIdentifier = getRevokedTokenIdentifier(accessToken);
        boolean found = false;
        // The row is written while the revocation notification is processed, so it is normally there already.
        // A short bounded poll only covers the write racing this assertion.
        for (int attempt = 0; attempt < REVOCATION_POLL_ATTEMPTS && !found; attempt++) {
            RevokedEventsDTO revokedEventsDTO = restAPIInternal.retrieveRevokedList();
            Assert.assertNotNull(revokedEventsDTO, "The revoked JWT internal data API returned no payload");
            List<RevokedJWTDTO> revokedJWTList = revokedEventsDTO.getRevokedJWTList();
            if (revokedJWTList != null) {
                for (RevokedJWTDTO revokedJWTDTO : revokedJWTList) {
                    if (revokedTokenIdentifier.equals(revokedJWTDTO.getJwtSignature())) {
                        found = true;
                        break;
                    }
                }
            }
            if (!found) {
                Thread.sleep(REVOCATION_POLL_INTERVAL_MILLIS);
            }
        }
        Assert.assertTrue(found, "The revoked token identifier " + revokedTokenIdentifier + " was not returned by "
                + "the internal revokedjwt data API for user mode " + userMode);
    }

    /**
     * Returns the value the revoked JWT store is keyed by. For a JWT access token that is the jti claim, and the
     * signature segment is the fallback used when the token carries no jti.
     */
    private String getRevokedTokenIdentifier(String jwtAccessToken) throws JSONException {

        String[] parts = jwtAccessToken.split("\\.");
        Assert.assertTrue(parts.length >= 2, "The access token is not a JWT, cannot resolve its identifier");
        String payload = new String(java.util.Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        JSONObject claims = new JSONObject(payload);
        if (claims.has("jti")) {
            return claims.getString("jti");
        }
        return parts.length > 2 ? parts[2] : "";
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {

        restAPIStore.deleteApplication(appId);
        undeployAndDeleteAPIRevisionsUsingRest(apiId, restAPIPublisher);
        restAPIPublisher.deleteAPI(apiId);
    }
}
