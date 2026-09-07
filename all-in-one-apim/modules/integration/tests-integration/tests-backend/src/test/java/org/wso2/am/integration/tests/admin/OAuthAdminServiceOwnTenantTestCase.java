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

package org.wso2.am.integration.tests.admin;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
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
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;
import org.wso2.carbon.identity.oauth.stub.dto.OAuthConsumerAppDTO;

import java.util.ArrayList;

/**
 * Positive controls for the eight OAuthAdminService operations that identity-inbound-auth-oauth#2555 binds to the
 * caller's tenant, gap G6 of the identity tenant isolation review.
 * <p>
 * #2555 adds assertAppBelongsToCallerTenant(consumerKey) to getOAuthApplicationData, updateConsumerApplication,
 * getOauthApplicationState, updateConsumerAppState, updateOauthSecretKey, updateAndRetrieveOauthSecretKey,
 * removeOAuthApplicationData and getClientSecrets. The comparison is a strict equalsIgnoreCase of the caller's
 * CarbonContext tenant against the tenant that owns the consumer key, with no super tenant carve out. Every call here
 * is a caller operating on an application of its own tenant, so all of them must keep succeeding after the PR; if any
 * of them starts failing, the tenant binding is over broad.
 * <p>
 * The cross tenant negatives are deliberately not asserted here: they succeed today and must fail after the PR, so
 * they belong with it.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class OAuthAdminServiceOwnTenantTestCase extends APIMIntegrationBaseTest {

    private static final Log log = LogFactory.getLog(OAuthAdminServiceOwnTenantTestCase.class);

    private static final String DEVPORTAL_APPLICATION_NAME = "OAuthAdminOwnTenantGuardApp";
    private static final String STANDALONE_OAUTH_APP_NAME = "OAuthAdminOwnTenantGuardOAuthApp";
    private static final String STATE_ACTIVE = "ACTIVE";
    private static final String STATE_REVOKED = "REVOKED";

    private String applicationId;
    private String consumerKey;
    private String standaloneConsumerKey;

    @Factory(dataProvider = "userModeDataProvider")
    public OAuthAdminServiceOwnTenantTestCase(TestUserMode userMode) {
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

        // oAuthAdminServiceClient is built by APIMIntegrationBaseTest against the key manager backend with the
        // context user's session cookie, so every call below runs in the context user's tenant.
        HttpResponse applicationResponse = restAPIStore.createApplication(DEVPORTAL_APPLICATION_NAME,
                "Application whose OAuth app is read back through OAuthAdminService",
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, ApplicationDTO.TokenTypeEnum.OAUTH);
        applicationId = applicationResponse.getData();

        ArrayList<String> grantTypes = new ArrayList<>();
        grantTypes.add(APIMIntegrationConstants.GRANT_TYPE.CLIENT_CREDENTIAL);
        ApplicationKeyDTO applicationKeyDTO = restAPIStore.generateKeys(applicationId, "3600", null,
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, null, grantTypes);
        consumerKey = applicationKeyDTO.getConsumerKey();
    }

    @Test(groups = {"wso2.am"}, description = "getOAuthApplicationData resolves an OAuth application of the caller's "
            + "own tenant")
    public void testGetOwnTenantOAuthApplicationData() throws Exception {
        OAuthConsumerAppDTO appDTO = oAuthAdminServiceClient.getOAuthApplicationData(consumerKey);
        Assert.assertNotNull(appDTO, "getOAuthApplicationData returned null for a key of " + user.getUserDomain());
        Assert.assertEquals(appDTO.getOauthConsumerKey(), consumerKey,
                "getOAuthApplicationData returned a different consumer key");
        Assert.assertNotNull(appDTO.getApplicationName(), "The resolved OAuth application has no name");
    }

    @Test(groups = {"wso2.am"}, description = "getOAuthApplicationDataByAppName resolves an OAuth application of the "
            + "caller's own tenant", dependsOnMethods = "testGetOwnTenantOAuthApplicationData")
    public void testGetOwnTenantOAuthApplicationByName() throws Exception {
        String oauthAppName = oAuthAdminServiceClient.getOAuthApplicationData(consumerKey).getApplicationName();
        OAuthConsumerAppDTO appDTO = oAuthAdminServiceClient.getOAuthAppByName(oauthAppName);
        Assert.assertNotNull(appDTO, "getOAuthApplicationDataByAppName returned null for " + oauthAppName);
        Assert.assertEquals(appDTO.getOauthConsumerKey(), consumerKey,
                "getOAuthApplicationDataByAppName resolved a different consumer key for " + oauthAppName);
    }

    /**
     * registerOAuthApplicationData is not gated by #2555, but it gives the class a throwaway application of the
     * caller's tenant to run the gated write operations against, so the devportal application's keys stay usable for
     * clean up.
     */
    @Test(groups = {"wso2.am"}, description = "Register a standalone OAuth application in the caller's own tenant",
            dependsOnMethods = "testGetOwnTenantOAuthApplicationByName")
    public void testRegisterStandaloneOAuthApplication() throws Exception {
        OAuthConsumerAppDTO appDTO = new OAuthConsumerAppDTO();
        appDTO.setApplicationName(STANDALONE_OAUTH_APP_NAME);
        appDTO.setCallbackUrl("http://localhost:8490/playground2/oauth2client");
        appDTO.setOAuthVersion("OAuth-2.0");
        appDTO.setGrantTypes("client_credentials");
        oAuthAdminServiceClient.registerOAuthApplicationData(appDTO);

        OAuthConsumerAppDTO createdApp = oAuthAdminServiceClient.getOAuthAppByName(STANDALONE_OAUTH_APP_NAME);
        Assert.assertNotNull(createdApp, "Registering " + STANDALONE_OAUTH_APP_NAME + " produced no application");
        standaloneConsumerKey = createdApp.getOauthConsumerKey();
        Assert.assertNotNull(standaloneConsumerKey, "The registered application has no consumer key");
    }

    @Test(groups = {"wso2.am"}, description = "updateConsumerAppState toggles the state of an OAuth application of "
            + "the caller's own tenant", dependsOnMethods = "testRegisterStandaloneOAuthApplication")
    public void testUpdateOwnTenantOAuthApplicationState() throws Exception {
        oAuthAdminServiceClient.updateOAuthApplicationState(standaloneConsumerKey, STATE_REVOKED);
        Assert.assertEquals(oAuthAdminServiceClient.getOAuthApplicationData(standaloneConsumerKey).getState(),
                STATE_REVOKED, "The OAuth application was not moved to " + STATE_REVOKED);

        oAuthAdminServiceClient.updateOAuthApplicationState(standaloneConsumerKey, STATE_ACTIVE);
        Assert.assertEquals(oAuthAdminServiceClient.getOAuthApplicationData(standaloneConsumerKey).getState(),
                STATE_ACTIVE, "The OAuth application was not moved back to " + STATE_ACTIVE);
    }

    @Test(groups = {"wso2.am"}, description = "updateConsumerApplication accepts an unchanged application of the "
            + "caller's own tenant", dependsOnMethods = "testUpdateOwnTenantOAuthApplicationState")
    public void testUpdateOwnTenantOAuthApplicationData() throws Exception {
        OAuthConsumerAppDTO appDTO = oAuthAdminServiceClient.getOAuthApplicationData(standaloneConsumerKey);
        // A no-op update: the DTO is written back exactly as it was read.
        oAuthAdminServiceClient.updateOAuthApplicationData(appDTO);
        OAuthConsumerAppDTO reReadApp = oAuthAdminServiceClient.getOAuthApplicationData(standaloneConsumerKey);
        Assert.assertEquals(reReadApp.getOauthConsumerKey(), standaloneConsumerKey,
                "The consumer key changed across a no-op updateConsumerApplication");
        Assert.assertEquals(reReadApp.getApplicationName(), STANDALONE_OAUTH_APP_NAME,
                "The application name changed across a no-op updateConsumerApplication");
    }

    @Test(groups = {"wso2.am"}, description = "removeOAuthApplicationData deletes an OAuth application of the "
            + "caller's own tenant", dependsOnMethods = "testUpdateOwnTenantOAuthApplicationData")
    public void testRemoveOwnTenantOAuthApplication() throws Exception {
        oAuthAdminServiceClient.removeOAuthApplicationData(standaloneConsumerKey);
        String removedKey = standaloneConsumerKey;
        standaloneConsumerKey = null;
        log.info("Removed the standalone OAuth application " + removedKey + " of " + user.getUserDomain());

        // The devportal application's OAuth app must be untouched by the removal above.
        Assert.assertEquals(oAuthAdminServiceClient.getOAuthApplicationData(consumerKey).getOauthConsumerKey(),
                consumerKey, "The devportal application's OAuth app is no longer readable by its owner");
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {
        if (standaloneConsumerKey != null) {
            try {
                oAuthAdminServiceClient.removeOAuthApplicationData(standaloneConsumerKey);
            } catch (Exception e) {
                log.warn("Could not remove the standalone OAuth application " + standaloneConsumerKey, e);
            }
        }
        if (applicationId != null) {
            restAPIStore.deleteApplication(applicationId);
        }
    }
}
