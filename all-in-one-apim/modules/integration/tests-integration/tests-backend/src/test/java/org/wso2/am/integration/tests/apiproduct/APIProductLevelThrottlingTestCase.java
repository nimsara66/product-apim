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

import com.google.gson.JsonElement;
import org.apache.http.HttpStatus;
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
import org.wso2.am.integration.clients.publisher.api.ApiException;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIOperationsDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIProductDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.ProductAPIDTO;
import org.wso2.am.integration.test.impl.ApiProductTestHelper;
import org.wso2.am.integration.test.impl.DtoFactory;
import org.wso2.am.integration.test.impl.RestAPIGatewayImpl;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.carbon.automation.engine.context.TestUserMode;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.wso2.am.integration.test.impl.ApiProductTestHelper.AUTH_TYPE_NONE;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.AUTH_TYPE_SECURED;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.assertInvocationStatus;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.createOperation;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.getURLMappings;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.selectResources;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.waitForGatewayAPIInfo;

/**
 * Tests the rate limits of API Product resources:
 * <ul>
 *     <li>An operation level API Product takes its resource rate limits from its API.</li>
 *     <li>A product level policy applies to every resource of the API Product, including unauthenticated ones, when
 *     the API Product is created, updated, copied to a new version or imported.</li>
 * </ul>
 * Every API Product is built from an API with a secured resource, /secured, with a resource level rate limit, and an
 * unauthenticated resource, /open, which is Unlimited.
 */
public class APIProductLevelThrottlingTestCase extends APIMIntegrationBaseTest {

    private static final String PRODUCT_POLICY = "ProductLevelThrottling5PerMin";
    private static final String RESOURCE_POLICY = "ProductLevelThrottling20PerMin";
    private static final String UNLIMITED = APIMIntegrationConstants.API_TIER.UNLIMITED;
    private static final String VERSION = "1.0.0";
    private static final String NEW_VERSION = "2.0.0";
    private static final String POLICY_CONTEXT = "/productlevelthrottling";
    private static final String API_NAME = "ProductLevelThrottlingAPI";
    private static final String OPERATION_LEVEL_PRODUCT_NAME = "ProductOperationLevelThrottling";
    private static final String POLICY_PRODUCT_NAME = "ProductLevelThrottling";
    private static final String IMPORT_PRODUCT_NAME = "ProductLevelThrottlingImport";

    private ApiProductTestHelper apiProductTestHelper;
    private RestAPIGatewayImpl restAPIGateway;
    private APIDTO api;
    private String policyProductId;

    @Factory(dataProvider = "userModeDataProvider")
    public APIProductLevelThrottlingTestCase(TestUserMode userMode) {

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
        addAdvancedPolicy(PRODUCT_POLICY, 5L);
        addAdvancedPolicy(RESOURCE_POLICY, 20L);
        api = apiProductTestHelper.createAPI(API_NAME, "productlevelthrottlingapi",
                gatewayUrlsWrk.getWebAppURLNhttp() + "response/", user.getUserName(), Arrays.asList(
                        createOperation("/secured", AUTH_TYPE_SECURED, RESOURCE_POLICY),
                        createOperation("/open", AUTH_TYPE_NONE, UNLIMITED)));
    }

    @Test(groups = {"wso2.am"}, description = "An operation level API Product takes its resource rate limits from "
            + "its API, a product level policy set by an update replaces them once a new revision is deployed, a "
            + "product level Unlimited policy makes every resource Unlimited, and removing it restores them")
    public void testOperationLevelAPIProductUsesAPIResourcePolicies() throws Exception {

        String productId = createProduct(OPERATION_LEVEL_PRODUCT_NAME, "/productoperationlevelthrottling",
                null).getId();
        apiProductTestHelper.createAndDeployAPIProductRevision(productId);
        assertPublisherPolicies(productId, RESOURCE_POLICY, UNLIMITED);
        assertGatewayPolicies(productId, RESOURCE_POLICY, UNLIMITED);

        APIProductDTO product = restAPIPublisher.getApiProduct(productId);
        product.setApiThrottlingPolicy(PRODUCT_POLICY);
        Assert.assertEquals(restAPIPublisher.updateAPIProduct(product).getStatusCode(), HttpStatus.SC_OK);
        assertPublisherPolicies(productId, PRODUCT_POLICY, PRODUCT_POLICY);
        // The update changes only the working copy. The Gateway keeps the deployed revision's rate limits until a new
        // revision is deployed.
        assertGatewayPolicies(productId, RESOURCE_POLICY, UNLIMITED);
        apiProductTestHelper.createAndDeployAPIProductRevision(productId);
        assertGatewayPolicies(productId, PRODUCT_POLICY, PRODUCT_POLICY);

        // A product level Unlimited policy is a product level policy too, so every resource is Unlimited.
        product = restAPIPublisher.getApiProduct(productId);
        product.setApiThrottlingPolicy(UNLIMITED);
        Assert.assertEquals(restAPIPublisher.updateAPIProduct(product).getStatusCode(), HttpStatus.SC_OK);
        assertPublisherPolicies(productId, UNLIMITED, UNLIMITED);

        product = restAPIPublisher.getApiProduct(productId);
        product.setApiThrottlingPolicy(null);
        Assert.assertEquals(restAPIPublisher.updateAPIProduct(product).getStatusCode(), HttpStatus.SC_OK);
        assertPublisherPolicies(productId, RESOURCE_POLICY, UNLIMITED);
    }

    @Test(groups = {"wso2.am"}, description = "The product level rate limit of an API Product applies to every "
            + "resource, including unauthenticated ones, and a change of the API's resource rate limits doesn't "
            + "change it")
    public void testProductLevelPolicyAppliesToAllResources() throws Exception {

        policyProductId = createProduct(POLICY_PRODUCT_NAME, POLICY_CONTEXT, PRODUCT_POLICY).getId();
        assertPublisherPolicies(policyProductId, PRODUCT_POLICY, PRODUCT_POLICY);
        // The API's resource rate limits don't reach an API Product with a product level policy.
        setAPIResourcePolicy("/open", RESOURCE_POLICY);
        try {
            assertPublisherPolicies(policyProductId, PRODUCT_POLICY, PRODUCT_POLICY);
        } finally {
            setAPIResourcePolicy("/open", UNLIMITED);
        }
        apiProductTestHelper.createAndDeployAPIProductRevision(policyProductId);
        apiProductTestHelper.publishAPIProduct(policyProductId);
        assertGatewayPolicies(policyProductId, PRODUCT_POLICY, PRODUCT_POLICY);

        String open = getAPIInvocationURLHttps(POLICY_CONTEXT.substring(1), VERSION) + "/open";
        assertInvocationStatus(open, new HashMap<>(), HttpStatus.SC_OK);
        waitUntilClockMinute();
        Assert.assertTrue(ApiProductTestHelper.isThrottled(open, new HashMap<>(), 15),
                "The product level rate limit is not applied to the unauthenticated resource");
    }

    @Test(groups = {"wso2.am"}, description = "A new version of an API Product keeps the product level rate limit "
            + "on every resource", dependsOnMethods = "testProductLevelPolicyAppliesToAllResources")
    public void testNewVersionOfAPIProductKeepsProductLevelPolicy() throws Exception {

        String copyId = apiProductTestHelper.copyAPIProduct(NEW_VERSION, policyProductId);
        Assert.assertEquals(restAPIPublisher.getApiProduct(copyId).getVersion(), NEW_VERSION);
        assertPublisherPolicies(copyId, PRODUCT_POLICY, PRODUCT_POLICY);
        apiProductTestHelper.createAndDeployAPIProductRevision(copyId);
        assertGatewayPolicies(copyId, PRODUCT_POLICY, PRODUCT_POLICY);
    }

    @Test(groups = {"wso2.am"}, description = "Importing an API Product applies the product level rate limit of the "
            + "archive to every resource, ignoring the resource rate limits in the archive")
    public void testImportAppliesProductLevelPolicyToAllResources() throws Exception {

        APIProductDTO product = createProduct(IMPORT_PRODUCT_NAME, "/productlevelthrottlingimport",
                PRODUCT_POLICY);
        File archive = ApiProductTestHelper.editExportedAPIProduct(restAPIPublisher.exportAPIProduct(
                IMPORT_PRODUCT_NAME, VERSION, product.getProvider(), "JSON"), data -> {
            data.addProperty("apiThrottlingPolicy", RESOURCE_POLICY);
            for (JsonElement productApi : data.getAsJsonArray("apis")) {
                for (JsonElement operation : productApi.getAsJsonObject().getAsJsonArray("operations")) {
                    operation.getAsJsonObject().addProperty("throttlingPolicy", UNLIMITED);
                }
            }
        });
        Assert.assertEquals(restAPIPublisher.importAPIProduct(archive, true, true).getStatusCode(),
                HttpStatus.SC_OK);

        Assert.assertEquals(restAPIPublisher.getApiProduct(product.getId()).getApiThrottlingPolicy(),
                RESOURCE_POLICY);
        assertPublisherPolicies(product.getId(), RESOURCE_POLICY, RESOURCE_POLICY);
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

        apiProductTestHelper.deleteArtifacts(Collections.emptyList(),
                Arrays.asList(OPERATION_LEVEL_PRODUCT_NAME, POLICY_PRODUCT_NAME, IMPORT_PRODUCT_NAME),
                Collections.singletonList(API_NAME));
        ApiProductTestHelper.deleteAdvancedThrottlingPolicies(restAPIAdmin,
                Arrays.asList(PRODUCT_POLICY, RESOURCE_POLICY));
    }

    private void addAdvancedPolicy(String name, long requestsPerMinute) throws Exception {

        ThrottleLimitDTO limit = DtoFactory.createThrottleLimitDTO(ThrottleLimitDTO.TypeEnum.REQUESTCOUNTLIMIT,
                DtoFactory.createRequestCountLimitDTO("min", 1, requestsPerMinute), null);
        ApiResponse<AdvancedThrottlePolicyDTO> response = restAPIAdmin.addAdvancedThrottlingPolicy(
                DtoFactory.createAdvancedThrottlePolicyDTO(name, "", "", false, limit, new ArrayList<>()));
        Assert.assertEquals(response.getStatusCode(), HttpStatus.SC_CREATED);
    }

    /**
     * Create a 1.0.0 API Product with both resources of the API.
     *
     * @param policy Product level rate limiting policy, or null for an operation level API Product
     */
    private APIProductDTO createProduct(String name, String context, String policy) throws ApiException {

        APIProductDTO product = DtoFactory.createApiProductDTO(user.getUserName(), name, context, VERSION,
                Collections.singletonList(selectResources(api, "/secured", "/open")),
                Collections.singletonList(UNLIMITED));
        product.setApiThrottlingPolicy(policy);
        return apiProductTestHelper.createAPIProduct(product);
    }

    /**
     * Change the rate limit of a resource of the API the API Products are built from.
     *
     * @param target Resource path
     * @param policy Rate limiting policy to set
     */
    private void setAPIResourcePolicy(String target, String policy) throws ApiException {

        api = restAPIPublisher.getAPIByID(api.getId());
        for (APIOperationsDTO operation : api.getOperations()) {
            if (target.equals(operation.getTarget())) {
                operation.setThrottlingPolicy(policy);
            }
        }
        api = restAPIPublisher.updateAPI(api);
    }

    private void assertPublisherPolicies(String apiProductId, String securedPolicy, String openPolicy)
            throws ApiException {

        Map<String, String> policies = new HashMap<>();
        for (ProductAPIDTO productApi : restAPIPublisher.getApiProduct(apiProductId).getApis()) {
            for (APIOperationsDTO operation : productApi.getOperations()) {
                policies.put(operation.getTarget(), operation.getThrottlingPolicy());
            }
        }
        Assert.assertEquals(policies.get("/secured"), securedPolicy, "Publisher rate limit of /secured");
        Assert.assertEquals(policies.get("/open"), openPolicy, "Publisher rate limit of /open");
    }

    private void assertGatewayPolicies(String apiProductId, String securedPolicy, String openPolicy)
            throws Exception {

        APIInfoDTO apiInfo = waitForGatewayAPIInfo(restAPIGateway, apiProductId, info -> info != null
                && hasPolicies(getURLMappings(info), securedPolicy, openPolicy));
        Map<String, URLMappingDTO> urlMappings = getURLMappings(apiInfo);
        Assert.assertEquals(urlMappings.get("GET /secured").getThrottlingPolicy(), securedPolicy,
                "Gateway rate limit of /secured");
        Assert.assertEquals(urlMappings.get("GET /open").getThrottlingPolicy(), openPolicy,
                "Gateway rate limit of /open");
    }

    private static boolean hasPolicies(Map<String, URLMappingDTO> urlMappings, String securedPolicy,
                                       String openPolicy) {

        return urlMappings.containsKey("GET /secured") && urlMappings.containsKey("GET /open")
                && securedPolicy.equals(urlMappings.get("GET /secured").getThrottlingPolicy())
                && openPolicy.equals(urlMappings.get("GET /open").getThrottlingPolicy());
    }
}
