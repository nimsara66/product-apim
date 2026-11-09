/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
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
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.utils.APIManagerIntegrationTestException;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.test.utils.http.client.HttpRequestUtil;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import javax.ws.rs.core.MediaType;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Checks that revoking with a refresh token makes the gateway reject the JWT access token issued with it.
 * This class runs with token persistence enabled (TokenPersistenceTestSuite). With token persistence disabled,
 * revoking a refresh token does not revoke the access token issued with it.
 */
public class JWTRefreshTokenRevocationTestCase extends APIManagerLifecycleBaseTest {

    private static final String APP_NAME = "JWTRefreshTokenRevocationTest-Application";
    private static final String API_NAME = "JWTRefreshTokenRevocationTestAPI";
    private static final String API_CONTEXT = "jwtRefreshTokenRevocationTestAPI";
    private static final String API_VERSION = "1.0.0";
    private static final String API_END_POINT_RESOURCE = "/customers/123";
    private static final String API_RESPONSE_DATA = "<id>123</id><name>John</name></Customer>";

    private String consumerKey;
    private String consumerSecret;
    private String apiId;
    private String appId;
    private String apiInvocationUrl;

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {

        super.init();

        //Create an Application with TokenType as JWT
        HttpResponse applicationResponse = restAPIStore.createApplication(APP_NAME,
                "This is a test Application", APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED,
                ApplicationDTO.TokenTypeEnum.JWT);
        appId = applicationResponse.getData();

        //Create the api creation request object
        String endpointUrl = getGatewayURLHttp() + "jaxrs_basic/services/customers/customerservice";
        APIRequest apiRequest = new APIRequest(API_NAME, API_CONTEXT, new URL(endpointUrl));
        apiRequest.setVersion(API_VERSION);
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiRequest.setTier(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiId = createPublishAndSubscribeToAPIUsingRest(apiRequest, restAPIPublisher, restAPIStore, appId,
                APIMIntegrationConstants.API_TIER.UNLIMITED);

        //Generate production keys that allow the password and refresh token grants
        ArrayList<String> grantTypes = new ArrayList<>();
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.CLIENT_CREDENTIAL);
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.PASSWORD);
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.REFRESH_CODE);
        ApplicationKeyDTO applicationKeyDTO = restAPIStore
                .generateKeys(appId, APIMIntegrationConstants.DEFAULT_TOKEN_VALIDITY_TIME, null,
                        ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION,
                        null, grantTypes);
        consumerKey = applicationKeyDTO.getConsumerKey();
        consumerSecret = applicationKeyDTO.getConsumerSecret();

        apiInvocationUrl = getAPIInvocationURLHttp(API_CONTEXT + "/" + API_VERSION + API_END_POINT_RESOURCE);

        waitForAPIDeploymentSync(user.getUserName(), API_NAME, API_VERSION_1_0_0,
                APIMIntegrationConstants.IS_API_EXISTS);
    }

    @Test(groups = "wso2.am", description = "testing jwt token revocation using the refresh token")
    public void testJWTTokenRevocationUsingRefreshToken() throws Exception {

        revokeUsingRefreshTokenAndVerify("&token_type_hint=refresh_token");
    }

    @Test(groups = "wso2.am", description = "testing jwt token revocation using the refresh token without a " +
            "token type hint")
    public void testJWTTokenRevocationUsingRefreshTokenWithoutTokenTypeHint() throws Exception {

        revokeUsingRefreshTokenAndVerify("");
    }

    /**
     * Gets an access token and a refresh token with the password grant, revokes using the refresh token, and checks
     * that the gateway rejects the access token issued with that refresh token.
     *
     * @param tokenTypeHintParameter token_type_hint request parameter to send, or an empty string to send none
     */
    private void revokeUsingRefreshTokenAndVerify(String tokenTypeHintParameter) throws Exception {

        // Request the openid scope so the user token does not replace the application token issued at key
        // generation (same user and scope), which has no refresh token.
        String tokenRequestBody = "grant_type=password&username=" + user.getUserName() + "&password=" +
                user.getPassword() + "&scope=openid";
        URL tokenEndpointURL = new URL(keyManagerHTTPSURL + "oauth2/token");
        JSONObject tokenResponse = new JSONObject(
                HTTPSClientUtils.doPost(tokenEndpointURL, tokenRequestBody, getClientCredentialsHeaders()).getData());
        String userAccessToken = tokenResponse.getString("access_token");
        String refreshToken = tokenResponse.getString("refresh_token");

        Map<String, String> requestHeaders = new HashMap<>();
        requestHeaders.put("accept", MediaType.TEXT_XML);
        requestHeaders.put("Authorization", "Bearer " + userAccessToken);

        // Test JWT token validity before revocation
        HttpResponse invocationResponse = HttpRequestUtil.doGet(apiInvocationUrl, requestHeaders);
        Assert.assertEquals(invocationResponse.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "Response code mismatched when invoking the API before revoking the refresh token");
        Assert.assertTrue(invocationResponse.getData().contains(API_RESPONSE_DATA),
                "Response data mismatched when invoking the API before revoking the refresh token." +
                        " Response Data:" + invocationResponse.getData());

        // Revoke using the refresh token
        URL revokeEndpointURL = new URL(keyManagerHTTPSURL + "oauth2/revoke");
        org.wso2.carbon.automation.test.utils.http.client.HttpResponse revokeResponse = HTTPSClientUtils.doPost(
                revokeEndpointURL, "token=" + refreshToken + tokenTypeHintParameter, getClientCredentialsHeaders());
        Assert.assertEquals(revokeResponse.getResponseCode(), 200, "Refresh token revocation request failed");

        // The access token issued with the revoked refresh token must be rejected
        assertTokenRejectedAfterRevocation(requestHeaders);
    }

    private Map<String, String> getClientCredentialsHeaders() {

        Map<String, String> headers = new HashMap<>();
        String basicAuthHeader = consumerKey + ":" + consumerSecret;
        byte[] encodedBytes = Base64.encodeBase64(basicAuthHeader.getBytes(StandardCharsets.UTF_8));
        headers.put("Authorization", "Basic " + new String(encodedBytes, StandardCharsets.UTF_8));
        return headers;
    }

    private void assertTokenRejectedAfterRevocation(Map<String, String> requestHeaders) throws Exception {

        boolean isTokenValid = true;
        HttpResponse invocationResponseAfterRevoked;
        int counter = 1;
        do {
            // Wait while the JMS message is received to the related JMS topic
            Thread.sleep(1000L);
            invocationResponseAfterRevoked = HttpRequestUtil.doGet(apiInvocationUrl, requestHeaders);
            int invocationResponseCodeAfterRevoked = invocationResponseAfterRevoked.getResponseCode();

            if (invocationResponseCodeAfterRevoked == HTTP_RESPONSE_CODE_UNAUTHORIZED) {
                isTokenValid = false;
            } else if (invocationResponseCodeAfterRevoked == HTTP_RESPONSE_CODE_OK) {
                isTokenValid = true;
            } else {
                throw new APIManagerIntegrationTestException("Unexpected response received when invoking the API. " +
                        "Response received :" + invocationResponseAfterRevoked.getData() + ":" +
                        invocationResponseAfterRevoked.getResponseMessage());
            }
            counter++;
        } while (isTokenValid && counter < 20);

        Assert.assertFalse(isTokenValid, "Access token revocation failed. API invocation response code is expected to" +
                " be : " + HTTP_RESPONSE_CODE_UNAUTHORIZED + ", but got " + invocationResponseAfterRevoked.getResponseCode());
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {

        restAPIStore.deleteApplication(appId);
        undeployAndDeleteAPIRevisionsUsingRest(apiId, restAPIPublisher);
        restAPIPublisher.deleteAPI(apiId);
    }
}
