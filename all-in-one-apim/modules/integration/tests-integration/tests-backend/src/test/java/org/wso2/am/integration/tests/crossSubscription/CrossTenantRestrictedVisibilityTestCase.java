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
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.admin.clients.user.RemoteUserStoreManagerServiceClient;
import org.wso2.am.integration.clients.publisher.api.v1.dto.DocumentDTO;
import org.wso2.am.integration.clients.store.api.ApiResponse;
import org.wso2.am.integration.clients.store.api.v1.ApiDocumentsApi;
import org.wso2.am.integration.clients.store.api.v1.dto.APIDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.APIInfoDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.APIListDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.DocumentListDTO;
import org.wso2.am.integration.test.impl.RestAPIPublisherImpl;
import org.wso2.am.integration.test.impl.RestAPIStoreImpl;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.um.ws.api.stub.ClaimValue;
import org.wso2.carbon.um.ws.api.stub.PermissionDTO;

import java.net.URL;
import java.util.Collections;

import static org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO.SubscriptionAvailabilityEnum.ALL_TENANTS;

/**
 * Covers the legitimate read paths of a RESTRICTED visibility API that lives in a tenant :
 * the provider tenant administrator, a plain provider tenant user who holds the visible role, the super tenant
 * administrator reading the provider tenant through the X-WSO2-Tenant header, and cross tenant browsing of a public
 * API of the same tenant.
 * <p>
 * The same role name ({@code sharedrole}) exists in both tenants on purpose. Reading the RESTRICTED API of
 * restrict2.com from restrict1.com through the X-WSO2-Tenant header (the colliding role name path) is deliberately
 * NOT asserted here : it returns 200 on the current product and 404 once the visibility permission check is bound to
 * the caller's own organization, so it is not stable across that change and belongs with the change itself.
 * Everything asserted below holds identically before and after that change.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class CrossTenantRestrictedVisibilityTestCase extends APIManagerLifecycleBaseTest {

    private static final String TENANT1_DOMAIN = "restrict1.com";
    private static final String TENANT2_DOMAIN = "restrict2.com";
    private static final String TENANT1_ADMIN = "restrictOneAdmin";
    private static final String TENANT2_ADMIN = "restrictTwoAdmin";
    private static final String TENANT2_USER = "restrictTwoUser";
    private static final String TENANT_ADMIN_PASSWORD = "wso2carbon";
    private static final String SHARED_ROLE = "sharedrole";

    private static final String API_VERSION = "1.0.0";
    private static final String RESTRICTED_API_NAME = "RestrictedVisibilityAPI";
    private static final String RESTRICTED_API_CONTEXT = "restrictedVisibilityAPI";
    private static final String PUBLIC_API_NAME = "PublicVisibilityAPI";
    private static final String PUBLIC_API_CONTEXT = "publicVisibilityAPI";
    private static final String BACKEND_END_POINT_POSTFIX = "am/sample/pizzashack/v1/api";
    private static final String DOCUMENT_NAME = "RestrictedVisibilityDoc";

    private static final int LISTING_POLL_ATTEMPTS = 15;
    private static final long LISTING_POLL_INTERVAL = 5000L;

    private RestAPIPublisherImpl apiPublisherRestClientTenant2;
    private RestAPIStoreImpl apiStoreRestClientTenant1Admin;
    private RestAPIStoreImpl apiStoreRestClientTenant2Admin;
    private RestAPIStoreImpl apiStoreRestClientTenant2User;
    private ApiDocumentsApi apiDocumentsApiTenant2User;
    private RemoteUserStoreManagerServiceClient tenant1UserStoreManager;
    private RemoteUserStoreManagerServiceClient tenant2UserStoreManager;

    private String apiEndPointUrl;
    private String restrictedApiId;
    private String publicApiId;
    private String documentId;

    @Factory(dataProvider = "userModeDataProvider")
    public CrossTenantRestrictedVisibilityTestCase(TestUserMode userMode) {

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

        tenantManagementServiceClient.addTenant(TENANT1_DOMAIN, TENANT_ADMIN_PASSWORD, TENANT1_ADMIN, "demo");
        tenantManagementServiceClient.addTenant(TENANT2_DOMAIN, TENANT_ADMIN_PASSWORD, TENANT2_ADMIN, "demo");

        tenant1UserStoreManager =
                new RemoteUserStoreManagerServiceClient(keyManagerContext.getContextUrls().getBackEndUrl(),
                        TENANT1_ADMIN.concat("@").concat(TENANT1_DOMAIN), TENANT_ADMIN_PASSWORD);
        tenant2UserStoreManager =
                new RemoteUserStoreManagerServiceClient(keyManagerContext.getContextUrls().getBackEndUrl(),
                        TENANT2_ADMIN.concat("@").concat(TENANT2_DOMAIN), TENANT_ADMIN_PASSWORD);

        // The same role name is defined in both tenants. Role names are not qualified by tenant anywhere in the
        // visibility check, which is what makes the colliding name interesting for the provider tenant.
        tenant1UserStoreManager.addRole(SHARED_ROLE, new String[]{TENANT1_ADMIN}, new PermissionDTO[0]);
        tenant2UserStoreManager.addRole(SHARED_ROLE, new String[]{TENANT2_ADMIN}, new PermissionDTO[0]);

        // A plain devportal user of the provider tenant. Internal/subscriber is the minimum role that allows the
        // devportal token to be issued, sharedrole is what the RESTRICTED API lists in visibleRoles.
        tenant2UserStoreManager.addUser(TENANT2_USER, TENANT_ADMIN_PASSWORD,
                new String[]{SHARED_ROLE, APIMIntegrationConstants.APIM_INTERNAL_ROLE.SUBSCRIBER},
                new ClaimValue[]{}, "default", false);

        apiPublisherRestClientTenant2 = new RestAPIPublisherImpl(TENANT2_ADMIN, TENANT_ADMIN_PASSWORD, TENANT2_DOMAIN,
                publisherURLHttps);
        apiStoreRestClientTenant1Admin = new RestAPIStoreImpl(TENANT1_ADMIN, TENANT_ADMIN_PASSWORD, TENANT1_DOMAIN,
                storeURLHttps);
        apiStoreRestClientTenant2Admin = new RestAPIStoreImpl(TENANT2_ADMIN, TENANT_ADMIN_PASSWORD, TENANT2_DOMAIN,
                storeURLHttps);
        apiStoreRestClientTenant2User = new RestAPIStoreImpl(TENANT2_USER, TENANT_ADMIN_PASSWORD, TENANT2_DOMAIN,
                storeURLHttps);

        // RestAPIStoreImpl does not expose the devportal document API, so a document client is attached to the same
        // authenticated ApiClient instead of changing tests-common.
        apiDocumentsApiTenant2User = new ApiDocumentsApi();
        apiDocumentsApiTenant2User.setApiClient(apiStoreRestClientTenant2User.apIsApi.getApiClient());

        restrictedApiId = createApi(RESTRICTED_API_NAME, RESTRICTED_API_CONTEXT, "restricted");
        publicApiId = createApi(PUBLIC_API_NAME, PUBLIC_API_CONTEXT, "public");

        DocumentDTO document = new DocumentDTO();
        document.setName(DOCUMENT_NAME);
        document.setSourceType(DocumentDTO.SourceTypeEnum.INLINE);
        document.setType(DocumentDTO.TypeEnum.HOWTO);
        document.setSummary("Document of the restricted visibility API");
        document.setVisibility(DocumentDTO.VisibilityEnum.API_LEVEL);
        org.wso2.carbon.automation.test.utils.http.client.HttpResponse documentResponse =
                apiPublisherRestClientTenant2.addDocument(restrictedApiId, document);
        Assert.assertEquals(documentResponse.getResponseCode(), HttpStatus.SC_OK,
                "Document creation failed for " + RESTRICTED_API_NAME + ". Response : " + documentResponse.getData());
        documentId = documentResponse.getData();
        apiPublisherRestClientTenant2.addContentDocument(restrictedApiId, documentId, "Sample content");
    }

    @Test(groups = {"wso2.am"}, description = "The provider tenant administrator can read the RESTRICTED API of its "
            + "own tenant from its own devportal")
    public void testRestrictedApiVisibleToProviderTenantAdmin() throws Exception {

        // No X-WSO2-Tenant header : the organization resolves to the caller's own tenant, which is also the
        // organization that owns the API.
        ApiResponse<APIDTO> response =
                apiStoreRestClientTenant2Admin.apIsApi.apisApiIdGetWithHttpInfo(restrictedApiId, null, null);
        Assert.assertEquals(response.getStatusCode(), HttpStatus.SC_OK,
                "The administrator of " + TENANT2_DOMAIN + " cannot read the RESTRICTED API of its own tenant");
        Assert.assertEquals(response.getData().getName(), RESTRICTED_API_NAME,
                "Unexpected API returned for " + restrictedApiId);
    }

    @Test(groups = {"wso2.am"}, description = "A plain provider tenant user holding the visible role can read the "
            + "RESTRICTED API, its documents and its swagger definition")
    public void testRestrictedApiVisibleToProviderTenantRoleHolder() throws Exception {

        ApiResponse<APIDTO> apiResponse =
                apiStoreRestClientTenant2User.apIsApi.apisApiIdGetWithHttpInfo(restrictedApiId, null, null);
        Assert.assertEquals(apiResponse.getStatusCode(), HttpStatus.SC_OK,
                "The " + TENANT2_DOMAIN + " user holding " + SHARED_ROLE + " cannot read the RESTRICTED API");
        Assert.assertEquals(apiResponse.getData().getName(), RESTRICTED_API_NAME,
                "Unexpected API returned for " + restrictedApiId);

        // Documents and the swagger definition go through the same visibility check as the API resource.
        ApiResponse<DocumentListDTO> documentResponse = apiDocumentsApiTenant2User
                .apisApiIdDocumentsGetWithHttpInfo(restrictedApiId, null, null, null, null);
        Assert.assertEquals(documentResponse.getStatusCode(), HttpStatus.SC_OK,
                "The " + TENANT2_DOMAIN + " user holding " + SHARED_ROLE + " cannot list the documents of the "
                        + "RESTRICTED API");
        Assert.assertNotNull(documentResponse.getData(), "Document list of the RESTRICTED API is null");
        Assert.assertNotNull(documentResponse.getData().getList(), "Document list of the RESTRICTED API is empty");
        boolean documentFound = false;
        for (org.wso2.am.integration.clients.store.api.v1.dto.DocumentDTO documentDTO
                : documentResponse.getData().getList()) {
            if (DOCUMENT_NAME.equals(documentDTO.getName())) {
                documentFound = true;
                break;
            }
        }
        Assert.assertTrue(documentFound,
                "Document " + DOCUMENT_NAME + " is not listed for the " + TENANT2_DOMAIN + " role holder");

        // getSwaggerByID asserts 200 internally and returns the definition.
        String swagger = apiStoreRestClientTenant2User.getSwaggerByID(restrictedApiId, null);
        Assert.assertNotNull(swagger, "Swagger definition of the RESTRICTED API is null for the role holder");
        Assert.assertTrue(swagger.contains(RESTRICTED_API_NAME),
                "Swagger definition returned for the RESTRICTED API does not belong to " + RESTRICTED_API_NAME
                        + ". Response : " + swagger);
    }

    @Test(groups = {"wso2.am"}, description = "The super tenant administrator can read the RESTRICTED API of a tenant "
            + "through the X-WSO2-Tenant header")
    public void testRestrictedApiVisibleToSuperTenantAdmin() throws Exception {

        // The super tenant administrator holds the API manager admin permission and is not bound to the provider
        // organization, so this cross organization read stays available.
        ApiResponse<APIDTO> response =
                restAPIStore.apIsApi.apisApiIdGetWithHttpInfo(restrictedApiId, TENANT2_DOMAIN, null);
        Assert.assertEquals(response.getStatusCode(), HttpStatus.SC_OK,
                "The super tenant administrator cannot read the RESTRICTED API of " + TENANT2_DOMAIN);
        Assert.assertEquals(response.getData().getName(), RESTRICTED_API_NAME,
                "Unexpected API returned for " + restrictedApiId);
    }

    @Test(groups = {"wso2.am"}, description = "A tenant administrator of another tenant can read a public API of the "
            + "provider tenant through the X-WSO2-Tenant header")
    public void testPublicApiVisibleCrossTenant() throws Exception {

        // Public visibility short circuits the visibility check before any organization comparison, so cross tenant
        // browsing of public APIs is unaffected by the organization binding.
        ApiResponse<APIDTO> response =
                apiStoreRestClientTenant1Admin.apIsApi.apisApiIdGetWithHttpInfo(publicApiId, TENANT2_DOMAIN, null);
        Assert.assertEquals(response.getStatusCode(), HttpStatus.SC_OK,
                "The administrator of " + TENANT1_DOMAIN + " cannot read the public API of " + TENANT2_DOMAIN);
        Assert.assertEquals(response.getData().getName(), PUBLIC_API_NAME,
                "Unexpected API returned for " + publicApiId);
    }

    @Test(groups = {"wso2.am"}, description = "The public API of the provider tenant is listed when another tenant "
            + "browses the provider tenant devportal")
    public void testPublicApiListedCrossTenant() throws Exception {

        // The devportal listing is served from the search index, which is populated asynchronously after publish,
        // so an API that was just published can be missing from the first listing. The sibling
        // CrossTenantSubscriptionTestCase.testVisibilityOfAPIFromOtherDomain2 retries the same call for the same
        // reason. Only the listing needs this, the direct GET /apis/{id} reads above do not go through the index.
        boolean publicApiFound = false;
        for (int attempt = 0; attempt < LISTING_POLL_ATTEMPTS && !publicApiFound; attempt++) {
            if (attempt > 0) {
                Thread.sleep(LISTING_POLL_INTERVAL);
            }
            APIListDTO apiList = apiStoreRestClientTenant1Admin.getAllAPIs(TENANT2_DOMAIN);
            Assert.assertNotNull(apiList, "API list of " + TENANT2_DOMAIN + " is null for " + TENANT1_DOMAIN);
            if (apiList.getList() == null) {
                continue;
            }
            for (APIInfoDTO apiInfoDTO : apiList.getList()) {
                if (publicApiId.equals(apiInfoDTO.getId())) {
                    publicApiFound = true;
                    break;
                }
            }
        }
        Assert.assertTrue(publicApiFound, "The public API of " + TENANT2_DOMAIN + " is not listed when "
                + TENANT1_DOMAIN + " browses the " + TENANT2_DOMAIN + " devportal");
    }

    @AfterClass(alwaysRun = true)
    public void destroyAPIs() throws Exception {

        if (documentId != null) {
            apiPublisherRestClientTenant2.deleteDocument(restrictedApiId, documentId);
        }
        if (restrictedApiId != null) {
            apiPublisherRestClientTenant2.deleteAPI(restrictedApiId);
        }
        if (publicApiId != null) {
            apiPublisherRestClientTenant2.deleteAPI(publicApiId);
        }
        if (tenant2UserStoreManager != null) {
            tenant2UserStoreManager.deleteUser(TENANT2_USER);
            tenant2UserStoreManager.deleteRole(SHARED_ROLE);
        }
        if (tenant1UserStoreManager != null) {
            tenant1UserStoreManager.deleteRole(SHARED_ROLE);
        }
        tenantManagementServiceClient.deleteTenant(TENANT1_DOMAIN);
        tenantManagementServiceClient.deleteTenant(TENANT2_DOMAIN);
        super.cleanUp();
    }

    /**
     * Create, publish and deploy an API in the provider tenant.
     *
     * @param name       API name
     * @param context    API context
     * @param visibility devportal visibility, {@code restricted} attaches the shared role to visibleRoles
     * @return the API id
     * @throws Exception if the API cannot be created
     */
    private String createApi(String name, String context, String visibility) throws Exception {

        APIRequest apiRequest = new APIRequest(name, context, new URL(apiEndPointUrl));
        apiRequest.setVersion(API_VERSION);
        apiRequest.setVisibility(visibility);
        if ("restricted".equals(visibility)) {
            apiRequest.setRoles(SHARED_ROLE);
        }
        apiRequest.setProvider(TENANT2_ADMIN.concat("@").concat(TENANT2_DOMAIN));
        apiRequest.setSecurityScheme(Collections.singletonList("oauth2"));
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiRequest.setSubscriptionAvailability(ALL_TENANTS.toString());
        return createAndPublishAPIUsingRest(apiRequest, apiPublisherRestClientTenant2, false);
    }
}
