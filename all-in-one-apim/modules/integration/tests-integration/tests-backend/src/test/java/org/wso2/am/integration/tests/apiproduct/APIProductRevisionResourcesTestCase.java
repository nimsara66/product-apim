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

package org.wso2.am.integration.tests.apiproduct;

import org.apache.commons.codec.binary.Base64;
import org.apache.http.HttpStatus;
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.admin.ApiResponse;
import org.wso2.am.integration.clients.admin.api.dto.AdvancedThrottlePolicyDTO;
import org.wso2.am.integration.clients.admin.api.dto.ThrottleLimitDTO;
import org.wso2.am.integration.clients.gateway.api.v2.dto.APIInfoDTO;
import org.wso2.am.integration.clients.gateway.api.v2.dto.URLMappingDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIOperationsDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIProductDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIRevisionDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIScopeDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.ProductAPIDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.ScopeDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.impl.ApiProductTestHelper;
import org.wso2.am.integration.test.impl.DtoFactory;
import org.wso2.am.integration.test.impl.RestAPIGatewayImpl;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.wso2.am.integration.test.impl.ApiProductTestHelper.AUTH_TYPE_NONE;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.AUTH_TYPE_SECURED;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.INVALID_CREDENTIALS;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.INVALID_SCOPE;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.MISSING_CREDENTIALS;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.assertInvocationError;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.assertInvocationStatus;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.createOperation;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.getURLMappings;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.selectResources;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.waitForGatewayAPIInfo;

/**
 * Tests that the Gateway enforces the resource settings (rate limit, scopes and security) of the deployed revision
 * of an API Product, and not the settings of its other revisions or its working copy, and that undeploying the
 * revision removes the API Product from the Gateway.
 * <p>
 * Needs [apim.api_product] enable_revision_based_resources = true in deployment.toml.
 * <p>
 * The API Product is built from two APIs, so the checks cover resources from several APIs. Its revisions:
 * <pre>
 * Resource  API          State A (revision 1)        State B (revision 2)
 * /tier     scoped API   Unlimited                   rate limited
 * /scoped   scoped API   scope A                     scope B
 * /open     scoped API   secured                     no security
 * /secure   secured API  no security                 secured
 * /control  secured API  secured, Unlimited          secured, Unlimited
 * </pre>
 * The scoped API keeps scope A on /keep, which isn't in the API Product, so scope A still exists in state B.
 */
public class APIProductRevisionResourcesTestCase extends APIMIntegrationBaseTest {

    private static final String POLICY_NAME = "ProductRevisionResources5PerMin";
    private static final String APPLICATION_NAME = "ProductRevisionResourcesApp";
    private static final String PRODUCT_NAME = "ProductRevisionResources";
    private static final String PATHS_PRODUCT_NAME = "ProductRevisionPaths";
    private static final String SCOPED_API_NAME = "ProductRevisionScopedAPI";
    private static final String SECURED_API_NAME = "ProductRevisionSecuredAPI";
    private static final String PATHS_API_NAME = "ProductRevisionPathsAPI";
    private static final String SCOPE_A = "product_revision_scope_a";
    private static final String SCOPE_B = "product_revision_scope_b";
    private static final String PRODUCT_CONTEXT = "/productrevisionresources";
    private static final String RESOURCE_PRODUCT_CONTEXT = "/productrevisionpaths";
    private static final String RESOURCE_API_CONTEXT = "/productrevisionpathsapi";
    private static final String VERSION = "1.0.0";
    private static final String WRONG_PASSWORD = "wrong-password";
    private static final List<String> PRODUCT_RESOURCES = Arrays.asList("/tier", "/scoped", "/open", "/secure",
            "/control");

    private ApiProductTestHelper apiProductTestHelper;
    private RestAPIGatewayImpl restAPIGateway;
    private APIDTO scopedApi;
    private APIDTO securedApi;
    private APIDTO resourceApi;
    private String productId;
    private String stateARevisionId;
    private String stateBRevisionId;
    private String resourceProductId;
    private String resourceRevision1Id;
    private String resourceRevision3Id;
    private String applicationId;
    private ApplicationKeyDTO applicationKey;

    @Factory(dataProvider = "userModeDataProvider")
    public APIProductRevisionResourcesTestCase(TestUserMode userMode) {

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
        apiProductTestHelper = new ApiProductTestHelper(restAPIPublisher, restAPIStore);
        restAPIGateway = new RestAPIGatewayImpl(user.getUserName(), user.getPassword(), user.getUserDomain());
        cleanUpArtifacts();
        String backendUrl = gatewayUrlsWrk.getWebAppURLNhttp() + "response/";

        ThrottleLimitDTO limit = DtoFactory.createThrottleLimitDTO(ThrottleLimitDTO.TypeEnum.REQUESTCOUNTLIMIT,
                DtoFactory.createRequestCountLimitDTO("min", 1, 5L), null);
        ApiResponse<AdvancedThrottlePolicyDTO> policyResponse = restAPIAdmin.addAdvancedThrottlingPolicy(
                DtoFactory.createAdvancedThrottlePolicyDTO(POLICY_NAME, "", "", false, limit, new ArrayList<>()));
        Assert.assertEquals(policyResponse.getStatusCode(), HttpStatus.SC_CREATED);

        // State A of the APIs
        scopedApi = apiProductTestHelper.createAPI(SCOPED_API_NAME, "productrevisionscopedapi",
                backendUrl, user.getUserName(), Arrays.asList(
                        createOperation("/tier", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED),
                        createOperation("/scoped", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED),
                        createOperation("/open", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED),
                        createOperation("/keep", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED)));
        scopedApi.setScopes(Arrays.asList(createLocalScope(SCOPE_A), createLocalScope(SCOPE_B)));
        setOperation(scopedApi, "/scoped", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED, SCOPE_A);
        setOperation(scopedApi, "/keep", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED, SCOPE_A);
        scopedApi = restAPIPublisher.updateAPI(scopedApi);
        securedApi = apiProductTestHelper.createAPI(SECURED_API_NAME, "productrevisionsecuredapi",
                backendUrl, user.getUserName(), Arrays.asList(
                        createOperation("/secure", AUTH_TYPE_NONE, APIMIntegrationConstants.API_TIER.UNLIMITED),
                        createOperation("/control", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED)));
        resourceApi = apiProductTestHelper.createAPI(PATHS_API_NAME, RESOURCE_API_CONTEXT.substring(1),
                backendUrl, user.getUserName(), Arrays.asList(
                        createOperation("/a", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED),
                        createOperation("/b", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED),
                        createOperation("/c", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED),
                        createOperation("/d", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED)));

        // Revision 1 of the API Product is state A. Basic auth is enabled to check that the security of the
        // deployed revision applies to every credential type.
        APIProductDTO product = DtoFactory.createApiProductDTO(user.getUserName(), PRODUCT_NAME,
                PRODUCT_CONTEXT, VERSION, Arrays.asList(selectResources(scopedApi, "/tier", "/scoped", "/open"),
                        selectResources(securedApi, "/secure", "/control")),
                Collections.singletonList(APIMIntegrationConstants.API_TIER.UNLIMITED));
        product.setSecurityScheme(Arrays.asList("oauth2", "basic_auth", "oauth_basic_auth_api_key_mandatory"));
        productId = apiProductTestHelper.createAPIProduct(product).getId();
        stateARevisionId = apiProductTestHelper.createAndDeployAPIProductRevision(productId);
        apiProductTestHelper.publishAPIProduct(productId);

        // State B of the APIs. Saving the API Product copies the resource settings of the APIs into it, and
        // revision 2 is state B.
        setOperation(scopedApi, "/tier", AUTH_TYPE_SECURED, POLICY_NAME);
        setOperation(scopedApi, "/scoped", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED, SCOPE_B);
        setOperation(scopedApi, "/open", AUTH_TYPE_NONE, APIMIntegrationConstants.API_TIER.UNLIMITED);
        scopedApi = restAPIPublisher.updateAPI(scopedApi);
        setOperation(securedApi, "/secure", AUTH_TYPE_SECURED, APIMIntegrationConstants.API_TIER.UNLIMITED);
        securedApi = restAPIPublisher.updateAPI(securedApi);
        Assert.assertEquals(restAPIPublisher.updateAPIProduct(restAPIPublisher.getApiProduct(productId))
                .getStatusCode(), HttpStatus.SC_OK);
        stateBRevisionId = apiProductTestHelper.createAndDeployAPIProductRevision(productId);

        resourceProductId = apiProductTestHelper.createAPIProduct(DtoFactory.createApiProductDTO(user.getUserName(),
                PATHS_PRODUCT_NAME, RESOURCE_PRODUCT_CONTEXT, VERSION,
                Collections.singletonList(selectResources(resourceApi, "/a", "/b", "/c")),
                Collections.singletonList(APIMIntegrationConstants.API_TIER.UNLIMITED))).getId();
        resourceRevision1Id = apiProductTestHelper.createAndDeployAPIProductRevision(resourceProductId);
        apiProductTestHelper.publishAPIProduct(resourceProductId);

        ApplicationDTO application = restAPIStore.addApplication(APPLICATION_NAME,
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, "", "");
        applicationId = application.getApplicationId();
        restAPIStore.subscribeToAPI(productId, applicationId, APIMIntegrationConstants.API_TIER.UNLIMITED);
        restAPIStore.subscribeToAPI(resourceProductId, applicationId, APIMIntegrationConstants.API_TIER.UNLIMITED);
        applicationKey = restAPIStore.generateKeys(applicationId, "3600", null,
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, null,
                Collections.singletonList(APIMIntegrationConstants.GRANT_TYPE.CLIENT_CREDENTIAL));
    }

    @Test(groups = {"wso2.am"}, description = "The Gateway enforces the rate limit, scopes and security of the "
            + "deployed revision of an API Product built from several APIs")
    public void testGatewayEnforcesDeployedRevisionOfAPIProduct() throws Exception {

        assertProductEnforcesState(true);

        waitUntilClockMinute();
        Assert.assertTrue(ApiProductTestHelper.isThrottled(productUrl(PRODUCT_CONTEXT, "/tier"),
                bearer(getAccessToken(null)), 15), "The rate limit of the deployed revision is not enforced on /tier");
    }

    @Test(groups = {"wso2.am"}, description = "Rolling an API Product back to an older revision enforces the "
            + "settings of that revision", dependsOnMethods = "testGatewayEnforcesDeployedRevisionOfAPIProduct")
    public void testRollbackToOlderRevisionOfAPIProduct() throws Exception {

        apiProductTestHelper.deployAPIProductRevision(productId, stateARevisionId);
        assertProductEnforcesState(false);
    }

    @Test(groups = {"wso2.am"}, description = "Rolling an API Product forward to a newer revision enforces the "
            + "settings of that revision", dependsOnMethods = "testRollbackToOlderRevisionOfAPIProduct")
    public void testRollForwardToNewerRevisionOfAPIProduct() throws Exception {

        apiProductTestHelper.deployAPIProductRevision(productId, stateBRevisionId);
        assertProductEnforcesState(true);
    }

    @Test(groups = {"wso2.am"}, description = "A revision created from a restored working copy enforces the "
            + "settings of that working copy", dependsOnMethods = "testRollForwardToNewerRevisionOfAPIProduct")
    public void testNewRevisionFromRestoredWorkingCopyOfAPIProduct() throws Exception {

        HttpResponse restoreResponse = restAPIPublisher.restoreAPIProductRevision(productId, stateARevisionId);
        Assert.assertEquals(restoreResponse.getResponseCode(), HttpStatus.SC_CREATED);
        // A restore changes only the working copy. The deployed revision stays state B.
        List<String> deployedRevisions = new ArrayList<>();
        for (APIRevisionDTO revision : restAPIPublisher.apiProductRevisionsApi
                .getAPIProductRevisions(productId, "deployed:true").getList()) {
            deployedRevisions.add(revision.getId());
        }
        Assert.assertEquals(deployedRevisions, Collections.singletonList(stateBRevisionId),
                "Deployed revisions after the restore");
        assertProductEnforcesState(true);

        apiProductTestHelper.createAndDeployAPIProductRevision(productId);
        Map<String, APIOperationsDTO> workingCopy = getProductOperations(productId);
        APIInfoDTO apiInfo = waitForGatewayAPIInfo(restAPIGateway, productId,
                info -> info != null && matchesOperations(getURLMappings(info), workingCopy));
        Map<String, URLMappingDTO> urlMappings = getURLMappings(apiInfo);
        Assert.assertEquals(urlMappings.keySet(), workingCopy.keySet());
        for (Map.Entry<String, APIOperationsDTO> operation : workingCopy.entrySet()) {
            URLMappingDTO urlMapping = urlMappings.get(operation.getKey());
            Assert.assertEquals(isNone(urlMapping), AUTH_TYPE_NONE.equals(operation.getValue().getAuthType()),
                    "Security of " + operation.getKey());
            Assert.assertEquals(urlMapping.getThrottlingPolicy(), operation.getValue().getThrottlingPolicy(),
                    "Rate limit of " + operation.getKey());
            Assert.assertEquals(toSet(urlMapping.getScopes()), toSet(operation.getValue().getScopes()),
                    "Scopes of " + operation.getKey());
        }
        assertInvocation(productUrl(PRODUCT_CONTEXT, "/open"), new HashMap<>(),
                isNone(urlMappings.get("GET /open")) ? HttpStatus.SC_OK : HttpStatus.SC_UNAUTHORIZED,
                MISSING_CREDENTIALS);
        assertInvocation(productUrl(PRODUCT_CONTEXT, "/secure"), new HashMap<>(),
                isNone(urlMappings.get("GET /secure")) ? HttpStatus.SC_OK : HttpStatus.SC_UNAUTHORIZED,
                MISSING_CREDENTIALS);
    }

    @Test(groups = {"wso2.am"}, description = "Resources removed from an API Product aren't served by a revision "
            + "deployed after the removal, and resources added are")
    public void testRevisionWithRemovedAndAddedResourcesOfAPIProduct() throws Exception {

        assertGatewayResources("/a", "/b", "/c");
        String token = getAccessToken(null);
        assertInvocationStatus(productUrl(RESOURCE_PRODUCT_CONTEXT, "/c"), bearer(token), HttpStatus.SC_OK);

        APIProductDTO product = restAPIPublisher.getApiProduct(resourceProductId);
        product.setApis(Collections.singletonList(selectResources(resourceApi, "/a", "/b", "/d")));
        Assert.assertEquals(restAPIPublisher.updateAPIProduct(product).getStatusCode(), HttpStatus.SC_OK);
        apiProductTestHelper.createAndDeployAPIProductRevision(resourceProductId);

        assertGatewayResources("/a", "/b", "/d");
        assertInvocationStatus(productUrl(RESOURCE_PRODUCT_CONTEXT, "/d"), bearer(token), HttpStatus.SC_OK);
        assertInvocationError(productUrl(RESOURCE_PRODUCT_CONTEXT, "/d"), new HashMap<>(), HttpStatus.SC_UNAUTHORIZED,
                MISSING_CREDENTIALS);
        assertInvocationStatus(productUrl(RESOURCE_PRODUCT_CONTEXT, "/c"), bearer(token), HttpStatus.SC_NOT_FOUND);
    }

    @Test(groups = {"wso2.am"}, description = "Rolling an API Product back to a revision with a removed resource "
            + "serves that resource again", dependsOnMethods = "testRevisionWithRemovedAndAddedResourcesOfAPIProduct")
    public void testRollbackToRevisionWithRemovedResourceOfAPIProduct() throws Exception {

        apiProductTestHelper.deployAPIProductRevision(resourceProductId, resourceRevision1Id);

        assertGatewayResources("/a", "/b", "/c");
        String token = getAccessToken(null);
        assertInvocationStatus(productUrl(RESOURCE_PRODUCT_CONTEXT, "/c"), bearer(token), HttpStatus.SC_OK);
        assertInvocationStatus(productUrl(RESOURCE_PRODUCT_CONTEXT, "/d"), bearer(token), HttpStatus.SC_NOT_FOUND);
    }

    @Test(groups = {"wso2.am"}, description = "A resource added back to an API Product with new settings uses the "
            + "new settings, not those of an older revision",
            dependsOnMethods = "testRollbackToRevisionWithRemovedResourceOfAPIProduct")
    public void testReAddedResourceOfAPIProductUsesNewSettings() throws Exception {

        resourceApi = restAPIPublisher.getAPIByID(resourceApi.getId());
        setOperation(resourceApi, "/c", AUTH_TYPE_NONE, APIMIntegrationConstants.API_TIER.UNLIMITED);
        resourceApi = restAPIPublisher.updateAPI(resourceApi);
        APIProductDTO product = restAPIPublisher.getApiProduct(resourceProductId);
        product.setApis(Collections.singletonList(selectResources(resourceApi, "/a", "/b", "/c", "/d")));
        Assert.assertEquals(restAPIPublisher.updateAPIProduct(product).getStatusCode(), HttpStatus.SC_OK);
        resourceRevision3Id = apiProductTestHelper.createAndDeployAPIProductRevision(resourceProductId);

        APIInfoDTO apiInfo = waitForGatewayAPIInfo(restAPIGateway, resourceProductId, info -> info != null
                && getURLMappings(info).containsKey("GET /c") && isNone(getURLMappings(info).get("GET /c")));
        Map<String, URLMappingDTO> urlMappings = getURLMappings(apiInfo);
        Assert.assertEquals(urlMappings.keySet(), new HashSet<>(Arrays.asList("GET /a", "GET /b", "GET /c",
                "GET /d")));
        Assert.assertTrue(isNone(urlMappings.get("GET /c")), "/c still has the security of an older revision");
        Assert.assertFalse(isNone(urlMappings.get("GET /d")));
        assertInvocationStatus(productUrl(RESOURCE_PRODUCT_CONTEXT, "/c"), new HashMap<>(), HttpStatus.SC_OK);
        assertInvocationError(productUrl(RESOURCE_PRODUCT_CONTEXT, "/d"), new HashMap<>(), HttpStatus.SC_UNAUTHORIZED,
                MISSING_CREDENTIALS);
    }

    @Test(groups = {"wso2.am"}, description = "Undeploying an API Product removes its secured and unauthenticated "
            + "resources from the Gateway, and deploying it again restores them. The API Product and its API are "
            + "deployed and undeployed independently",
            dependsOnMethods = "testReAddedResourceOfAPIProductUsesNewSettings")
    public void testUndeployRemovesAPIProductFromGateway() throws Exception {

        String secured = productUrl(RESOURCE_PRODUCT_CONTEXT, "/a");
        String open = productUrl(RESOURCE_PRODUCT_CONTEXT, "/c");
        Map<String, String> token = bearer(getAccessToken(null));
        // The API is deployed on its own too. Its secured resource returns 401 without a token while the API is on the
        // Gateway, and 404 once it isn't.
        String apiRevisionId = apiProductTestHelper.createAndDeployAPIRevision(resourceApi.getId());
        String api = productUrl(RESOURCE_API_CONTEXT, "/a");
        assertInvocationError(api, new HashMap<>(), HttpStatus.SC_UNAUTHORIZED, MISSING_CREDENTIALS);

        apiProductTestHelper.undeployAPIProductRevision(resourceProductId, resourceRevision3Id);
        Assert.assertNull(waitForGatewayAPIInfo(restAPIGateway, resourceProductId, Objects::isNull),
                "The Gateway still has data for the undeployed API Product");
        assertInvocationStatus(secured, token, HttpStatus.SC_NOT_FOUND);
        assertInvocationStatus(open, new HashMap<>(), HttpStatus.SC_NOT_FOUND);
        // Undeploying the API Product leaves its API on the Gateway.
        assertInvocationError(api, new HashMap<>(), HttpStatus.SC_UNAUTHORIZED, MISSING_CREDENTIALS);

        apiProductTestHelper.deployAPIProductRevision(resourceProductId, resourceRevision3Id);
        assertInvocationStatus(secured, token, HttpStatus.SC_OK);
        assertInvocationStatus(open, new HashMap<>(), HttpStatus.SC_OK);

        // Undeploying the API leaves the API Product on the Gateway.
        apiProductTestHelper.undeployAPIRevision(resourceApi.getId(), apiRevisionId);
        assertInvocationStatus(api, new HashMap<>(), HttpStatus.SC_NOT_FOUND);
        assertInvocationStatus(secured, token, HttpStatus.SC_OK);
        assertInvocationStatus(open, new HashMap<>(), HttpStatus.SC_OK);
    }

    @AfterClass(alwaysRun = true)
    public void destroy() {

        if (apiProductTestHelper != null) {
            cleanUpArtifacts();
        }
    }

    /**
     * Delete the artifacts created by this test class, and any left by name, so that a run starts clean after an
     * interrupted one.
     */
    private void cleanUpArtifacts() {

        apiProductTestHelper.deleteArtifacts(Collections.singletonList(APPLICATION_NAME),
                Arrays.asList(PRODUCT_NAME, PATHS_PRODUCT_NAME),
                Arrays.asList(SCOPED_API_NAME, SECURED_API_NAME, PATHS_API_NAME));
        ApiProductTestHelper.deleteAdvancedThrottlingPolicies(restAPIAdmin, Collections.singletonList(POLICY_NAME));
    }

    /**
     * Check the Gateway data and calls of the API Product against state A or state B.
     *
     * @param stateB true if state B is expected, false for state A
     */
    private void assertProductEnforcesState(boolean stateB) throws Exception {

        String tier = stateB ? POLICY_NAME : APIMIntegrationConstants.API_TIER.UNLIMITED;
        APIInfoDTO apiInfo = waitForGatewayAPIInfo(restAPIGateway, productId, info -> info != null
                && getURLMappings(info).containsKey("GET /tier") && getURLMappings(info).containsKey("GET /open")
                && tier.equals(getURLMappings(info).get("GET /tier").getThrottlingPolicy())
                && isNone(getURLMappings(info).get("GET /open")) == stateB);
        Map<String, URLMappingDTO> urlMappings = getURLMappings(apiInfo);
        Assert.assertEquals(urlMappings.keySet(), new HashSet<>(Arrays.asList("GET /tier", "GET /scoped",
                "GET /open", "GET /secure", "GET /control")));
        Assert.assertEquals(urlMappings.get("GET /tier").getThrottlingPolicy(), tier, "Rate limit of /tier");
        Assert.assertEquals(toSet(urlMappings.get("GET /scoped").getScopes()),
                Collections.singleton(stateB ? SCOPE_B : SCOPE_A), "Scopes of /scoped");
        Assert.assertEquals(isNone(urlMappings.get("GET /open")), stateB, "Security of /open");
        Assert.assertEquals(isNone(urlMappings.get("GET /secure")), !stateB, "Security of /secure");
        Assert.assertFalse(isNone(urlMappings.get("GET /control")), "Security of /control");
        Assert.assertEquals(urlMappings.get("GET /control").getThrottlingPolicy(),
                APIMIntegrationConstants.API_TIER.UNLIMITED, "Rate limit of /control");

        String scoped = productUrl(PRODUCT_CONTEXT, "/scoped");
        String open = productUrl(PRODUCT_CONTEXT, "/open");
        String secure = productUrl(PRODUCT_CONTEXT, "/secure");
        Map<String, String> wrongPassword = basicAuth(user.getUserName(), WRONG_PASSWORD);
        assertInvocation(scoped, bearer(getAccessToken(SCOPE_A)), stateB ? HttpStatus.SC_FORBIDDEN : HttpStatus.SC_OK,
                INVALID_SCOPE);
        assertInvocation(scoped, bearer(getAccessToken(SCOPE_B)), stateB ? HttpStatus.SC_OK : HttpStatus.SC_FORBIDDEN,
                INVALID_SCOPE);
        assertInvocationError(scoped, bearer(getAccessToken(null)), HttpStatus.SC_FORBIDDEN, INVALID_SCOPE);
        assertInvocation(open, new HashMap<>(), stateB ? HttpStatus.SC_OK : HttpStatus.SC_UNAUTHORIZED,
                MISSING_CREDENTIALS);
        assertInvocation(secure, new HashMap<>(), stateB ? HttpStatus.SC_UNAUTHORIZED : HttpStatus.SC_OK,
                MISSING_CREDENTIALS);
        assertInvocation(open, wrongPassword, stateB ? HttpStatus.SC_OK : HttpStatus.SC_UNAUTHORIZED,
                INVALID_CREDENTIALS);
        assertInvocation(secure, wrongPassword, stateB ? HttpStatus.SC_UNAUTHORIZED : HttpStatus.SC_OK,
                INVALID_CREDENTIALS);
        assertInvocationStatus(productUrl(PRODUCT_CONTEXT, "/control"), bearer(getAccessToken(null)), HttpStatus.SC_OK);
    }

    /**
     * Assert that a resource returns the expected status, and if it is an error, the expected error code.
     *
     * @param errorCode Error code expected if the status is an error
     */
    private static void assertInvocation(String url, Map<String, String> headers, int expectedStatus,
                                         String errorCode) throws Exception {

        if (expectedStatus == HttpStatus.SC_OK) {
            assertInvocationStatus(url, headers, expectedStatus);
        } else {
            assertInvocationError(url, headers, expectedStatus, errorCode);
        }
    }

    private void assertGatewayResources(String... resources) throws Exception {

        HashSet<String> expected = new HashSet<>();
        for (String resource : resources) {
            expected.add("GET " + resource);
        }
        APIInfoDTO apiInfo = waitForGatewayAPIInfo(restAPIGateway, resourceProductId,
                info -> info != null && getURLMappings(info).keySet().equals(expected));
        Assert.assertEquals(getURLMappings(apiInfo).keySet(), expected,
                "The Gateway data doesn't match the resources of the deployed revision");
    }

    private boolean matchesOperations(Map<String, URLMappingDTO> urlMappings,
                                      Map<String, APIOperationsDTO> operations) {

        if (!urlMappings.keySet().equals(operations.keySet())) {
            return false;
        }
        for (Map.Entry<String, APIOperationsDTO> operation : operations.entrySet()) {
            URLMappingDTO urlMapping = urlMappings.get(operation.getKey());
            if (isNone(urlMapping) != AUTH_TYPE_NONE.equals(operation.getValue().getAuthType())
                    || !Objects.equals(operation.getValue().getThrottlingPolicy(), urlMapping.getThrottlingPolicy())
                    || !toSet(operation.getValue().getScopes()).equals(toSet(urlMapping.getScopes()))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Get the resources of the working copy of an API Product, as the Publisher shows them, keyed by "VERB /path".
     */
    private Map<String, APIOperationsDTO> getProductOperations(String apiProductId) throws Exception {

        Map<String, APIOperationsDTO> operations = new HashMap<>();
        for (ProductAPIDTO api : restAPIPublisher.getApiProduct(apiProductId).getApis()) {
            for (APIOperationsDTO operation : api.getOperations()) {
                operations.put(operation.getVerb() + " " + operation.getTarget(), operation);
            }
        }
        Assert.assertEquals(operations.size(), PRODUCT_RESOURCES.size());
        return operations;
    }

    private static Set<String> toSet(List<String> values) {

        return values == null ? Collections.emptySet() : new HashSet<>(values);
    }

    private static boolean isNone(URLMappingDTO urlMapping) {

        return AUTH_TYPE_NONE.equals(urlMapping.getAuthScheme());
    }

    private static void setOperation(APIDTO api, String target, String authType, String throttlingPolicy,
                                     String... scopes) {

        for (APIOperationsDTO operation : api.getOperations()) {
            if (target.equals(operation.getTarget())) {
                operation.setAuthType(authType);
                operation.setThrottlingPolicy(throttlingPolicy);
                operation.setScopes(new ArrayList<>(Arrays.asList(scopes)));
                return;
            }
        }
        Assert.fail("Resource " + target + " not found in API " + api.getName());
    }

    private static APIScopeDTO createLocalScope(String name) {

        ScopeDTO scope = new ScopeDTO();
        scope.setName(name);
        scope.setDisplayName(name);
        scope.setBindings(new ArrayList<>());
        APIScopeDTO apiScope = new APIScopeDTO();
        apiScope.setScope(scope);
        apiScope.setShared(false);
        return apiScope;
    }

    private String productUrl(String context, String resource) throws Exception {

        return getAPIInvocationURLHttps(context.substring(1), VERSION) + resource;
    }

    /**
     * Get a client credentials token of the application.
     *
     * @param scope Scope to request, or null for none
     */
    private String getAccessToken(String scope) throws Exception {

        String requestBody = "grant_type=client_credentials" + (scope == null ? "" : "&scope=" + scope);
        HttpResponse response = restAPIStore.generateUserAccessKey(applicationKey.getConsumerKey(),
                applicationKey.getConsumerSecret(), requestBody, new URL(keyManagerHTTPSURL + "oauth2/token"));
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_OK, response.getData());
        JSONObject tokenResponse = new JSONObject(response.getData());
        if (scope != null) {
            Assert.assertTrue(Arrays.asList(tokenResponse.getString("scope").split(" ")).contains(scope),
                    "Scope " + scope + " was not granted");
        }
        return tokenResponse.getString("access_token");
    }

    private static Map<String, String> bearer(String accessToken) {

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + accessToken);
        return headers;
    }

    private static Map<String, String> basicAuth(String username, String password) {

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Basic " + Base64.encodeBase64String(
                (username + ":" + password).getBytes(StandardCharsets.UTF_8)));
        return headers;
    }
}
