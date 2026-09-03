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

package org.wso2.am.integration.tests.crossSubscription;

import org.apache.http.HttpStatus;
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.store.api.ApiException;
import org.wso2.am.integration.clients.store.api.ApiResponse;
import org.wso2.am.integration.clients.store.api.v1.dto.APIDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.SubscriptionDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.SubscriptionListDTO;
import org.wso2.am.integration.test.impl.RestAPIAdminImpl;
import org.wso2.am.integration.test.impl.RestAPIPublisherImpl;
import org.wso2.am.integration.test.impl.RestAPIStoreImpl;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpRequestUtil;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO.SubscriptionAvailabilityEnum.ALL_TENANTS;
import static org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO.SubscriptionAvailabilityEnum.CURRENT_TENANT;
import static org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO.SubscriptionAvailabilityEnum.SPECIFIC_TENANTS;

/**
 * Covers the subscriptionAvailability dimension of the cross tenant subscription feature :
 * SPECIFIC_TENANTS / CURRENT_TENANT enforcement on the devportal, the isSubscriptionAvailable flag, end to end
 * invocation with keys of the provider tenant key manager, publisher side block / unblock authorization and
 * subscription / application removal propagation to the gateway.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class CrossTenantSubscriptionAvailabilityTestCase extends APIManagerLifecycleBaseTest {

    private static final String TENANT3_DOMAIN = "crosstenant3.com";
    private static final String TENANT4_DOMAIN = "crosstenant4.com";
    private static final String TENANT3_ADMIN = "thirdTenantAdmin";
    private static final String TENANT4_ADMIN = "fourthTenantAdmin";
    private static final String TENANT_ADMIN_PASSWORD = "wso2carbon";
    private static final String UNKNOWN_TENANT_DOMAIN = "unknown-tenant.com";
    private static final String RESIDENT_KEY_MANAGER = "Resident Key Manager";

    private static final String API_VERSION = "1.0.0";
    private static final String API_ALL_NAME = "CrossTenantAvailAllAPI";
    private static final String API_ALL_CONTEXT = "crossTenantAvailAll";
    private static final String API_SPECIFIC_NAME = "CrossTenantAvailSpecificAPI";
    private static final String API_SPECIFIC_CONTEXT = "crossTenantAvailSpecific";
    private static final String API_CURRENT_NAME = "CrossTenantAvailCurrentAPI";
    private static final String API_CURRENT_CONTEXT = "crossTenantAvailCurrent";
    private static final String BACKEND_END_POINT_POSTFIX = "am/sample/pizzashack/v1/api";
    private static final String INVOCATION_RESOURCE = "/menu";

    private static final String TENANT4_APP_NAME = "Tenant4CrossApp";
    private static final String SUPER_TENANT_APP_NAME = "SuperTenantCrossApp";
    private static final String TENANT3_APP_NAME = "Tenant3LocalApp";
    private static final String BLOCK_STATE_BLOCKED = "BLOCKED";

    private static final long INVOCATION_POLL_INTERVAL = 3000L;
    private static final long INVOCATION_POLL_TIMEOUT = 60000L;
    private static final long INVOCATION_POLL_TIMEOUT_LONG = 90000L;

    private RestAPIPublisherImpl apiPublisherRestClientTenant3;
    private RestAPIPublisherImpl apiPublisherRestClientTenant4;
    private RestAPIStoreImpl apiStoreRestClientTenant3;
    private RestAPIStoreImpl apiStoreRestClientTenant4;
    private RestAPIStoreImpl apiStoreRestClientTenant4InTenant3Portal;
    private RestAPIAdminImpl restAPIAdminTenant3;
    private RestAPIAdminImpl restAPIAdminTenant4;

    private String apiEndPointUrl;
    private String apiAllId;
    private String apiSpecificId;
    private String apiCurrentId;
    private String residentKMTenant3;
    private String residentKMTenant4;

    private ApplicationDTO tenant4Application;
    private ApplicationDTO superTenantApplication;
    private ApplicationDTO tenant3Application;

    private SubscriptionDTO tenant4SubscriptionToSpecificApi;
    private SubscriptionDTO tenant4SubscriptionToAllApi;
    private String tenant4TokenFromTenant3KM;
    private String crossTenantSubscriptionId;

    @Factory(dataProvider = "userModeDataProvider")
    public CrossTenantSubscriptionAvailabilityTestCase(TestUserMode userMode) {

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
        apiEndPointUrl = gatewayUrlsWrk.getWebAppURLHttp() + BACKEND_END_POINT_POSTFIX;

        tenantManagementServiceClient.addTenant(TENANT3_DOMAIN, TENANT_ADMIN_PASSWORD, TENANT3_ADMIN, "demo");
        tenantManagementServiceClient.addTenant(TENANT4_DOMAIN, TENANT_ADMIN_PASSWORD, TENANT4_ADMIN, "demo");

        apiPublisherRestClientTenant3 = new RestAPIPublisherImpl(TENANT3_ADMIN, TENANT_ADMIN_PASSWORD, TENANT3_DOMAIN,
                publisherURLHttps);
        apiPublisherRestClientTenant4 = new RestAPIPublisherImpl(TENANT4_ADMIN, TENANT_ADMIN_PASSWORD, TENANT4_DOMAIN,
                publisherURLHttps);
        apiStoreRestClientTenant3 = new RestAPIStoreImpl(TENANT3_ADMIN, TENANT_ADMIN_PASSWORD, TENANT3_DOMAIN,
                publisherURLHttps);
        apiStoreRestClientTenant4 = new RestAPIStoreImpl(TENANT4_ADMIN, TENANT_ADMIN_PASSWORD, TENANT4_DOMAIN,
                publisherURLHttps);
        restAPIAdminTenant3 = new RestAPIAdminImpl(TENANT3_ADMIN, TENANT_ADMIN_PASSWORD, TENANT3_DOMAIN,
                publisherURLHttps);
        restAPIAdminTenant4 = new RestAPIAdminImpl(TENANT4_ADMIN, TENANT_ADMIN_PASSWORD, TENANT4_DOMAIN,
                publisherURLHttps);

        // Represents the tenant4 admin browsing the tenant3 devportal. The devportal attaches X-WSO2-Tenant to
        // every request in that mode, including the ones whose REST definition does not declare the parameter.
        // The ApiClient is shared by all Api objects of this instance, which matches the switched portal.
        apiStoreRestClientTenant4InTenant3Portal = new RestAPIStoreImpl(TENANT4_ADMIN, TENANT_ADMIN_PASSWORD,
                TENANT4_DOMAIN, publisherURLHttps);
        apiStoreRestClientTenant4InTenant3Portal.subscriptionIndividualApi.getApiClient()
                .addDefaultHeader("X-WSO2-Tenant", TENANT3_DOMAIN);

        apiAllId = createApi(API_ALL_NAME, API_ALL_CONTEXT, ALL_TENANTS.toString());
        apiSpecificId = createApi(API_SPECIFIC_NAME, API_SPECIFIC_CONTEXT, null);
        apiCurrentId = createApi(API_CURRENT_NAME, API_CURRENT_CONTEXT, null);

        // APIRequest cannot carry the allowed tenant list, so switch the API to SPECIFIC_TENANTS with an update.
        org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO specificApiDto =
                apiPublisherRestClientTenant3.getAPIByID(apiSpecificId);
        specificApiDto.setSubscriptionAvailability(SPECIFIC_TENANTS);
        specificApiDto.setSubscriptionAvailableTenants(Collections.singletonList(TENANT4_DOMAIN));
        apiPublisherRestClientTenant3.updateAPI(specificApiDto, apiSpecificId);

        org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO updatedSpecificApiDto =
                apiPublisherRestClientTenant3.getAPIByID(apiSpecificId);
        Assert.assertEquals(updatedSpecificApiDto.getSubscriptionAvailability(), SPECIFIC_TENANTS,
                "Subscription availability SPECIFIC_TENANTS was not persisted for " + API_SPECIFIC_NAME);
        Assert.assertEquals(updatedSpecificApiDto.getSubscriptionAvailableTenants(),
                Collections.singletonList(TENANT4_DOMAIN),
                "Subscription available tenants were not persisted for " + API_SPECIFIC_NAME);

        org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO currentApiDto =
                apiPublisherRestClientTenant3.getAPIByID(apiCurrentId);
        Assert.assertEquals(currentApiDto.getSubscriptionAvailability(), CURRENT_TENANT,
                "Default subscription availability of " + API_CURRENT_NAME + " is not CURRENT_TENANT");

        tenant4Application = apiStoreRestClientTenant4.addApplication(TENANT4_APP_NAME,
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, "", "");
        superTenantApplication = restAPIStore.addApplication(SUPER_TENANT_APP_NAME,
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, "", "");
        tenant3Application = apiStoreRestClientTenant3.addApplication(TENANT3_APP_NAME,
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, "", "");

        for (org.wso2.am.integration.clients.admin.api.dto.KeyManagerInfoDTO keyManagerInfoDTO :
                restAPIAdminTenant3.getKeyManagers().getList()) {
            if (RESIDENT_KEY_MANAGER.equals(keyManagerInfoDTO.getName())) {
                residentKMTenant3 = keyManagerInfoDTO.getId();
            }
        }
        for (org.wso2.am.integration.clients.admin.api.dto.KeyManagerInfoDTO keyManagerInfoDTO :
                restAPIAdminTenant4.getKeyManagers().getList()) {
            if (RESIDENT_KEY_MANAGER.equals(keyManagerInfoDTO.getName())) {
                residentKMTenant4 = keyManagerInfoDTO.getId();
            }
        }
        Assert.assertNotNull(residentKMTenant3, "Resident key manager of " + TENANT3_DOMAIN + " not found");
        Assert.assertNotNull(residentKMTenant4, "Resident key manager of " + TENANT4_DOMAIN + " not found");
    }

    @Test(groups = {"wso2.am"}, description = "isSubscriptionAvailable is true for a tenant listed in "
            + "subscriptionAvailableTenants")
    public void testSpecificTenantsFlagVisibleToListedTenant() throws ApiException {

        ApiResponse<APIDTO> response =
                apiStoreRestClientTenant4.apIsApi.apisApiIdGetWithHttpInfo(apiSpecificId, TENANT3_DOMAIN, null);
        Assert.assertEquals(response.getStatusCode(), HttpStatus.SC_OK,
                "Listed tenant cannot read the SPECIFIC_TENANTS API of " + TENANT3_DOMAIN);
        Assert.assertEquals(response.getData().isIsSubscriptionAvailable(), Boolean.TRUE,
                "isSubscriptionAvailable is not true for the listed tenant " + TENANT4_DOMAIN);
    }

    @Test(groups = {"wso2.am"}, description = "isSubscriptionAvailable is false for a tenant that is not listed in "
            + "subscriptionAvailableTenants")
    public void testSpecificTenantsFlagHiddenFromUnlistedTenant() throws ApiException {

        APIDTO api = restAPIStore.getAPI(apiSpecificId, TENANT3_DOMAIN);
        Assert.assertNotNull(api, "Public SPECIFIC_TENANTS API is not visible to the super tenant");
        Assert.assertEquals(api.getName(), API_SPECIFIC_NAME, "Unexpected API returned for " + apiSpecificId);
        Assert.assertEquals(api.isIsSubscriptionAvailable(), Boolean.FALSE,
                "isSubscriptionAvailable is not false for the unlisted super tenant");
    }

    @Test(groups = {"wso2.am"}, description = "isSubscriptionAvailable is false cross tenant for a CURRENT_TENANT API "
            + "and true for an ALL_TENANTS API")
    public void testCurrentTenantFlagHiddenCrossTenant() throws ApiException {

        APIDTO currentTenantApi = apiStoreRestClientTenant4.getAPI(apiCurrentId, TENANT3_DOMAIN);
        Assert.assertNotNull(currentTenantApi, "Public CURRENT_TENANT API is not visible cross tenant");
        Assert.assertEquals(currentTenantApi.isIsSubscriptionAvailable(), Boolean.FALSE,
                "isSubscriptionAvailable is not false for a CURRENT_TENANT API read from " + TENANT4_DOMAIN);

        APIDTO allTenantsApi = apiStoreRestClientTenant4.getAPI(apiAllId, TENANT3_DOMAIN);
        Assert.assertNotNull(allTenantsApi, "Public ALL_TENANTS API is not visible cross tenant");
        Assert.assertEquals(allTenantsApi.isIsSubscriptionAvailable(), Boolean.TRUE,
                "isSubscriptionAvailable is not true for an ALL_TENANTS API read from " + TENANT4_DOMAIN);
    }

    @Test(groups = {"wso2.am"}, description = "A tenant listed in subscriptionAvailableTenants can subscribe to the "
            + "SPECIFIC_TENANTS API")
    public void testSubscribeSpecificTenantsFromListedTenant() throws Exception {

        tenant4SubscriptionToSpecificApi = apiStoreRestClientTenant4.subscribeToAPI(apiSpecificId,
                tenant4Application.getApplicationId(), APIMIntegrationConstants.API_TIER.UNLIMITED, TENANT3_DOMAIN);
        Assert.assertNotNull(tenant4SubscriptionToSpecificApi, "Subscription was not created for the listed tenant");
        Assert.assertNotNull(tenant4SubscriptionToSpecificApi.getSubscriptionId(),
                "Subscription id is null for the listed tenant subscription");
    }

    @Test(groups = {"wso2.am"}, description = "A tenant that is not listed in subscriptionAvailableTenants cannot "
            + "subscribe to the SPECIFIC_TENANTS API")
    public void testSubscribeSpecificTenantsFromUnlistedTenantNegative() {

        SubscriptionDTO subscription = new SubscriptionDTO();
        subscription.setApplicationId(superTenantApplication.getApplicationId());
        subscription.setApiId(apiSpecificId);
        subscription.setThrottlingPolicy(APIMIntegrationConstants.API_TIER.UNLIMITED);
        try {
            restAPIStore.subscriptionIndividualApi.subscriptionsPostWithHttpInfo(subscription, TENANT3_DOMAIN);
            Assert.fail("Subscription created from a tenant that is not in subscriptionAvailableTenants");
        } catch (ApiException e) {
            // APIConsumerImpl.checkSubscriptionAllowed throws APIMgtAuthorizationFailedException which the devportal
            // maps to 403 through RestApiUtil.handleAuthorizationFailure.
            Assert.assertEquals(e.getCode(), HttpStatus.SC_FORBIDDEN,
                    "Unexpected status code for a subscription from an unlisted tenant. Response body : "
                            + e.getResponseBody());
        }
    }

    @Test(groups = {"wso2.am"}, description = "A CURRENT_TENANT API cannot be subscribed to from another tenant")
    public void testSubscribeCurrentTenantApiCrossTenantNegative() {

        SubscriptionDTO subscription = new SubscriptionDTO();
        subscription.setApplicationId(tenant4Application.getApplicationId());
        subscription.setApiId(apiCurrentId);
        subscription.setThrottlingPolicy(APIMIntegrationConstants.API_TIER.UNLIMITED);
        try {
            apiStoreRestClientTenant4.subscriptionIndividualApi.subscriptionsPostWithHttpInfo(subscription,
                    TENANT3_DOMAIN);
            Assert.fail("Subscription created cross tenant for a CURRENT_TENANT API");
        } catch (ApiException e) {
            Assert.assertEquals(e.getCode(), HttpStatus.SC_FORBIDDEN,
                    "Unexpected status code for a cross tenant subscription to a CURRENT_TENANT API. Response body : "
                            + e.getResponseBody());
        }
    }

    @Test(groups = {"wso2.am"}, description = "A CURRENT_TENANT API can be subscribed to from its own tenant")
    public void testSubscribeCurrentTenantApiFromOwnTenant() throws Exception {

        SubscriptionDTO subscription = apiStoreRestClientTenant3.subscribeToAPI(apiCurrentId,
                tenant3Application.getApplicationId(), APIMIntegrationConstants.API_TIER.UNLIMITED, TENANT3_DOMAIN);
        Assert.assertNotNull(subscription, "Same tenant subscription to a CURRENT_TENANT API failed");
        Assert.assertNotNull(subscription.getSubscriptionId(),
                "Subscription id is null for the same tenant subscription");
    }

    @Test(groups = {"wso2.am"}, description = "Invoke a provider tenant API with keys issued by the provider tenant "
            + "key manager", dependsOnMethods = {"testSubscribeSpecificTenantsFromListedTenant"})
    public void testInvokeProviderApiWithKeysFromProviderTenantKeyManager() throws Exception {

        tenant4SubscriptionToAllApi = apiStoreRestClientTenant4.subscribeToAPI(apiAllId,
                tenant4Application.getApplicationId(), APIMIntegrationConstants.API_TIER.UNLIMITED, TENANT3_DOMAIN);
        Assert.assertNotNull(tenant4SubscriptionToAllApi, "Cross tenant subscription to the ALL_TENANTS API failed");
        crossTenantSubscriptionId = tenant4SubscriptionToAllApi.getSubscriptionId();
        Assert.assertNotNull(crossTenantSubscriptionId, "Subscription id of the cross tenant subscription is null");

        ApplicationKeyDTO keys = apiStoreRestClientTenant4.generateKeys(tenant4Application.getApplicationId(),
                APIMIntegrationConstants.DEFAULT_TOKEN_VALIDITY_TIME, "",
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, new ArrayList<>(),
                Arrays.asList("client_credentials", "password"), residentKMTenant3);
        Assert.assertNotNull(keys, "Keys were not generated with the key manager of " + TENANT3_DOMAIN);
        Assert.assertNotNull(keys.getConsumerKey(), "Consumer key is null");
        Assert.assertNotNull(keys.getConsumerSecret(), "Consumer secret is null");

        tenant4TokenFromTenant3KM = generateAccessToken(apiStoreRestClientTenant4, keys);
        HttpResponse response = invokeUntil(tenant4TokenFromTenant3KM, HttpStatus.SC_OK, INVOCATION_POLL_TIMEOUT);
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_OK,
                "Invocation of the " + TENANT3_DOMAIN + " API with keys of its own key manager failed. Response : "
                        + response.getData());
    }

    @Test(groups = {"wso2.am"}, description = "Keys issued by the subscriber tenant key manager cannot be used against "
            + "the provider tenant API",
            dependsOnMethods = {"testInvokeProviderApiWithKeysFromProviderTenantKeyManager"})
    public void testInvokeProviderApiWithKeysFromSubscriberTenantKeyManagerNegative() throws Exception {

        ApplicationKeyDTO ownTenantKeys = apiStoreRestClientTenant4.generateKeys(
                tenant4Application.getApplicationId(), APIMIntegrationConstants.DEFAULT_TOKEN_VALIDITY_TIME, "",
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, new ArrayList<>(),
                Arrays.asList("client_credentials", "password"), residentKMTenant4);
        Assert.assertNotNull(ownTenantKeys, "Keys were not generated with the key manager of " + TENANT4_DOMAIN);

        String ownTenantToken = generateAccessToken(apiStoreRestClientTenant4, ownTenantKeys);
        // The token is issued and signed in the subscriber tenant, and the provider tenant resident key manager
        // fails JWT validation for it. The gateway therefore returns API_AUTH_INVALID_CREDENTIALS (900901), which
        // GatewayUtils maps to 401, before any subscription or key mapping check runs.
        HttpResponse response = invokeUntil(ownTenantToken, HttpStatus.SC_UNAUTHORIZED, INVOCATION_POLL_TIMEOUT);
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_UNAUTHORIZED,
                "Unexpected status code when invoking the " + TENANT3_DOMAIN + " API with keys of the "
                        + TENANT4_DOMAIN + " key manager. Response : " + response.getData());
    }

    @Test(groups = {"wso2.am"}, description = "The publisher of the provider tenant sees the cross tenant "
            + "subscription and can block and unblock it",
            dependsOnMethods = {"testInvokeProviderApiWithKeysFromProviderTenantKeyManager"})
    public void testPublisherOfProviderTenantSeesAndBlocksCrossTenantSubscription() throws Exception {

        org.wso2.am.integration.clients.publisher.api.v1.dto.SubscriptionListDTO subscriptions =
                apiPublisherRestClientTenant3.getSubscriptionByAPIID(apiAllId);
        Assert.assertNotNull(subscriptions, "Publisher subscription list of " + API_ALL_NAME + " is null");
        Assert.assertNotNull(subscriptions.getList(), "Publisher subscription list of " + API_ALL_NAME + " is empty");
        String subscriptionId = null;
        for (org.wso2.am.integration.clients.publisher.api.v1.dto.SubscriptionDTO subscriptionDTO :
                subscriptions.getList()) {
            if (subscriptionDTO.getApplicationInfo() != null && tenant4Application.getApplicationId()
                    .equals(subscriptionDTO.getApplicationInfo().getApplicationId())) {
                subscriptionId = subscriptionDTO.getSubscriptionId();
                break;
            }
        }
        Assert.assertNotNull(subscriptionId, "The publisher of " + TENANT3_DOMAIN
                + " cannot see the cross tenant subscription of application " + TENANT4_APP_NAME);
        Assert.assertEquals(subscriptionId, crossTenantSubscriptionId,
                "Publisher and devportal report different subscription ids for the cross tenant subscription");

        apiPublisherRestClientTenant3.subscriptionsApi.blockSubscription(subscriptionId, BLOCK_STATE_BLOCKED, null);
        // A blocked subscription sets KeyValidationStatus.API_BLOCKED (900907). GatewayUtils.handleAuthFailure maps
        // only API_AUTH_FORBIDDEN, API_AUTH_INCORRECT_API_RESOURCE, API_OAUTH_INVALID_AUDIENCES and INVALID_SCOPE to
        // 403, so a blocked subscription surfaces as 401.
        HttpResponse blockedResponse = invokeUntil(tenant4TokenFromTenant3KM, HttpStatus.SC_UNAUTHORIZED,
                INVOCATION_POLL_TIMEOUT);
        Assert.assertEquals(blockedResponse.getResponseCode(), HttpStatus.SC_UNAUTHORIZED,
                "Unexpected status code after blocking the cross tenant subscription. Response : "
                        + blockedResponse.getData());

        apiPublisherRestClientTenant3.subscriptionsApi.unBlockSubscription(subscriptionId, null);
        HttpResponse unblockedResponse = invokeUntil(tenant4TokenFromTenant3KM, HttpStatus.SC_OK,
                INVOCATION_POLL_TIMEOUT);
        Assert.assertEquals(unblockedResponse.getResponseCode(), HttpStatus.SC_OK,
                "Unexpected status code after unblocking the cross tenant subscription. Response : "
                        + unblockedResponse.getData());
    }

    @Test(groups = {"wso2.am"}, description = "A publisher of another tenant cannot block the cross tenant "
            + "subscription", dependsOnMethods = {"testPublisherOfProviderTenantSeesAndBlocksCrossTenantSubscription"})
    public void testPublisherOfOtherTenantCannotBlockSubscriptionNegative() throws Exception {

        try {
            apiPublisherRestClientTenant4.subscriptionsApi.blockSubscription(crossTenantSubscriptionId,
                    BLOCK_STATE_BLOCKED, null);
            Assert.fail("The publisher of " + TENANT4_DOMAIN + " blocked a subscription of a " + TENANT3_DOMAIN
                    + " API");
        } catch (org.wso2.am.integration.clients.publisher.api.ApiException e) {
            // Publisher SubscriptionsApiServiceImpl.validateAndGetSubscription returns 404 when the caller
            // organization differs from the organization of the subscribed API.
            Assert.assertEquals(e.getCode(), HttpStatus.SC_NOT_FOUND,
                    "Unexpected status code when a publisher of another tenant blocks the subscription. "
                            + "Response body : " + e.getResponseBody());
        }
        HttpResponse response = invokeUntil(tenant4TokenFromTenant3KM, HttpStatus.SC_OK, INVOCATION_POLL_TIMEOUT);
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_OK,
                "The subscription was affected by the failed block attempt of another tenant. Response : "
                        + response.getData());
    }

    @Test(groups = {"wso2.am"}, description = "An unknown X-WSO2-Tenant header is rejected with 400")
    public void testUnknownTenantHeaderRejected() {

        try {
            apiStoreRestClientTenant4.apIsApi.apisApiIdGetWithHttpInfo(apiAllId, UNKNOWN_TENANT_DOMAIN, null);
            Assert.fail("An unknown X-WSO2-Tenant header value was accepted");
        } catch (ApiException e) {
            Assert.assertEquals(e.getCode(), HttpStatus.SC_BAD_REQUEST,
                    "Unexpected status code for an unknown X-WSO2-Tenant header. Response body : "
                            + e.getResponseBody());
        }
    }

    @Test(groups = {"wso2.am"}, description = "Unsubscribing a cross tenant subscription revokes gateway access",
            dependsOnMethods = {"testPublisherOfOtherTenantCannotBlockSubscriptionNegative"})
    public void testUnsubscribeCrossTenantSubscription() throws Exception {

        // DELETE /subscriptions/{id} resolves the organization from the request context, so without the
        // X-WSO2-Tenant header the API would be looked up in the caller's own tenant. The devportal attaches the
        // header on every request while the user browses another tenant's portal, so the test does the same.
        HttpResponse deleteResponse = apiStoreRestClientTenant4InTenant3Portal
                .removeSubscriptionWithHttpInfo(crossTenantSubscriptionId);
        Assert.assertEquals(deleteResponse.getResponseCode(), HttpStatus.SC_OK,
                "Cross tenant unsubscribe did not return 200");

        SubscriptionListDTO subscriptions = apiStoreRestClientTenant4
                .getAllSubscriptionsOfApplication(tenant4Application.getApplicationId(), TENANT3_DOMAIN);
        Assert.assertNotNull(subscriptions, "Subscription list of " + TENANT4_APP_NAME + " is null");
        if (subscriptions.getList() != null) {
            for (SubscriptionDTO subscriptionDTO : subscriptions.getList()) {
                Assert.assertNotEquals(subscriptionDTO.getApiId(), apiAllId,
                        "The removed cross tenant subscription is still listed for " + TENANT4_APP_NAME);
            }
        }

        HttpResponse response = invokeUntil(tenant4TokenFromTenant3KM, HttpStatus.SC_FORBIDDEN,
                INVOCATION_POLL_TIMEOUT_LONG);
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_FORBIDDEN,
                "The gateway still accepts the token after the cross tenant subscription was removed. Response : "
                        + response.getData());
    }

    @Test(groups = {"wso2.am"}, description = "Deleting the subscriber tenant application revokes gateway access to "
            + "the provider tenant API", dependsOnMethods = {"testUnsubscribeCrossTenantSubscription"})
    public void testDeleteSubscriberApplicationRevokesGatewayAccess() throws Exception {

        SubscriptionDTO resubscription = apiStoreRestClientTenant4.subscribeToAPI(apiAllId,
                tenant4Application.getApplicationId(), APIMIntegrationConstants.API_TIER.UNLIMITED, TENANT3_DOMAIN);
        Assert.assertNotNull(resubscription, "Re-subscription to the ALL_TENANTS API failed");
        HttpResponse resubscribedResponse = invokeUntil(tenant4TokenFromTenant3KM, HttpStatus.SC_OK,
                INVOCATION_POLL_TIMEOUT_LONG);
        Assert.assertEquals(resubscribedResponse.getResponseCode(), HttpStatus.SC_OK,
                "Invocation failed after re-subscribing the cross tenant application. Response : "
                        + resubscribedResponse.getData());

        apiStoreRestClientTenant4.deleteApplication(tenant4Application.getApplicationId());
        tenant4Application = null;

        // Deleting the application publishes REMOVE_APPLICATION_KEYMAPPING, the gateway puts the consumer key into
        // its revoked consumer key map, and JWTValidator rejects the token as API_AUTH_INVALID_CREDENTIALS
        // (900901 -> 401) before subscription validation, so the API_AUTH_RESOURCE_FORBIDDEN path is not reached.
        HttpResponse response = invokeUntil(tenant4TokenFromTenant3KM, HttpStatus.SC_UNAUTHORIZED,
                INVOCATION_POLL_TIMEOUT_LONG);
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_UNAUTHORIZED,
                "The gateway still accepts the token after the subscriber tenant application was deleted. Response : "
                        + response.getData());
    }

    @AfterClass(alwaysRun = true)
    public void destroyAPIs() throws Exception {

        if (tenant4Application != null) {
            apiStoreRestClientTenant4.deleteApplication(tenant4Application.getApplicationId());
        }
        if (superTenantApplication != null) {
            restAPIStore.deleteApplication(superTenantApplication.getApplicationId());
        }
        if (tenant3Application != null) {
            apiStoreRestClientTenant3.deleteApplication(tenant3Application.getApplicationId());
        }
        if (apiAllId != null) {
            apiPublisherRestClientTenant3.deleteAPI(apiAllId);
        }
        if (apiSpecificId != null) {
            apiPublisherRestClientTenant3.deleteAPI(apiSpecificId);
        }
        if (apiCurrentId != null) {
            apiPublisherRestClientTenant3.deleteAPI(apiCurrentId);
        }
        tenantManagementServiceClient.deleteTenant(TENANT3_DOMAIN);
        tenantManagementServiceClient.deleteTenant(TENANT4_DOMAIN);
        super.cleanUp();
    }

    /**
     * Create, publish and deploy an API in the provider tenant.
     *
     * @param name                     API name
     * @param context                  API context
     * @param subscriptionAvailability subscription availability value, null to keep the product default
     * @return the API id
     * @throws Exception if the API cannot be created
     */
    private String createApi(String name, String context, String subscriptionAvailability) throws Exception {

        APIRequest apiRequest = new APIRequest(name, context, new URL(apiEndPointUrl));
        apiRequest.setVersion(API_VERSION);
        apiRequest.setVisibility("public");
        apiRequest.setProvider(TENANT3_ADMIN.concat("@").concat(TENANT3_DOMAIN));
        apiRequest.setSecurityScheme(Collections.singletonList("oauth2"));
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);
        if (subscriptionAvailability != null) {
            apiRequest.setSubscriptionAvailability(subscriptionAvailability);
        }
        return createAndPublishAPIUsingRest(apiRequest, apiPublisherRestClientTenant3, false);
    }

    /**
     * Generate a client credentials access token for the given application keys.
     *
     * @param storeRestClient devportal client used to call the token endpoint
     * @param applicationKey  the generated application keys
     * @return the access token
     * @throws Exception if the token cannot be generated
     */
    private String generateAccessToken(RestAPIStoreImpl storeRestClient, ApplicationKeyDTO applicationKey)
            throws Exception {

        URL tokenEndpointURL = new URL(keyManagerHTTPSURL + "oauth2/token");
        HttpResponse httpResponse = storeRestClient.generateUserAccessKey(applicationKey.getConsumerKey(),
                applicationKey.getConsumerSecret(), "grant_type=client_credentials", tokenEndpointURL);
        JSONObject tokenResponse = new JSONObject(httpResponse.getData());
        String accessToken = tokenResponse.getString("access_token");
        Assert.assertNotNull(accessToken, "Access token generation failed");
        return accessToken;
    }

    /**
     * Invoke the ALL_TENANTS API of the provider tenant through the gateway.
     *
     * @param accessToken bearer token
     * @return the gateway response
     * @throws Exception if the invocation fails
     */
    private HttpResponse invokeAllTenantsApi(String accessToken) throws Exception {

        Map<String, String> requestHeader = new HashMap<>();
        requestHeader.put("Authorization", "Bearer " + accessToken);
        requestHeader.put("accept", "application/json");
        return HttpRequestUtil.doGet(getAPIInvocationURLHttps(
                        "t/".concat(TENANT3_DOMAIN).concat("/").concat(API_ALL_CONTEXT), API_VERSION)
                + INVOCATION_RESOURCE, requestHeader);
    }

    /**
     * Poll the gateway until the expected status code is observed or the timeout elapses.
     *
     * @param accessToken        bearer token
     * @param expectedStatusCode the status code to wait for
     * @param timeoutMillis      how long to keep polling
     * @return the last gateway response
     * @throws Exception if the invocation fails
     */
    private HttpResponse invokeUntil(String accessToken, int expectedStatusCode, long timeoutMillis) throws Exception {

        long deadline = System.currentTimeMillis() + timeoutMillis;
        HttpResponse response = invokeAllTenantsApi(accessToken);
        while (response.getResponseCode() != expectedStatusCode && System.currentTimeMillis() < deadline) {
            Thread.sleep(INVOCATION_POLL_INTERVAL);
            response = invokeAllTenantsApi(accessToken);
        }
        return response;
    }
}
