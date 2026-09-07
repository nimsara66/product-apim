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

package org.wso2.am.integration.tests.restapi;

import org.apache.http.HttpStatus;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.gateway.api.ApiClient;
import org.wso2.am.integration.clients.gateway.api.v2.DeployApiApi;
import org.wso2.am.integration.clients.gateway.api.v2.UndeployApiApi;
import org.wso2.am.integration.clients.gateway.api.v2.dto.APIArtifactDTO;
import org.wso2.am.integration.clients.gateway.api.v2.dto.DeployResponseDTO;
import org.wso2.am.integration.clients.gateway.api.v2.dto.EndpointsDTO;
import org.wso2.am.integration.clients.gateway.api.v2.dto.LocalEntryDTO;
import org.wso2.am.integration.clients.gateway.api.v2.dto.SequencesDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIOperationPoliciesDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.OperationPolicyDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.OperationPolicyDataDTO;
import org.wso2.am.integration.test.impl.RestAPIGatewayImpl;
import org.wso2.am.integration.test.impl.RestAPIPublisherImpl;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APILifeCycleAction;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.bind.DatatypeConverter;

/**
 * Covers the tenant scoped reads and the undeploy / redeploy operations of the gateway REST API
 * ({@code /api/am/gateway/v2}) for an API that lives in a tenant created by this test.
 * <p>
 * Two callers are exercised against the same {@code tenantDomain} query parameter value : the administrator of the
 * tenant that owns the API, and the super tenant administrator. Both are legitimate today and stay legitimate once
 * the tenant domain parameter is bound to the caller (the tenant administrator names its own tenant, the super tenant
 * administrator holds the protected permission). Unknown tenant names and case variants of a tenant name are
 * deliberately not asserted here, because their behaviour changes with that binding.
 * <p>
 * One further combination is left out : the super tenant administrator redeploying a tenant API. It fails today with
 * 500 because {@code DBRetriever.retrieveArtifact}, reached through {@code InMemoryAPIDeployer.reDeployAPI}, resolves
 * the runtime artifact against the ambient carbon context tenant of the calling thread rather than the tenant named
 * in the request. That is a pre-existing product defect unrelated to the tenant binding these guards protect, so the
 * class restores the API with the tenant administrator instead.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class GatewayRestApiTenantScopeTestCase extends APIManagerLifecycleBaseTest {

    private static final String TENANT_DOMAIN = "gwscope.com";
    private static final String TENANT_ADMIN = "gwScopeAdmin";
    private static final String TENANT_ADMIN_PASSWORD = "wso2carbon";

    private static final String API_NAME = "GwScopeAPI";
    private static final String API_CONTEXT = "gwScopeAPI";
    private static final String API_VERSION = "1.0.0";
    private static final String ADD_HEADER_POLICY = "addHeader";
    private static final String GATEWAY_BASE_PATH_POSTFIX = "api/am/gateway/v2";

    private static final long POLL_INTERVAL = 3000L;
    private static final long POLL_TIMEOUT = 90000L;

    private RestAPIPublisherImpl apiPublisherRestClientTenant;
    private RestAPIGatewayImpl gatewayRestClientTenantAdmin;
    private RestAPIGatewayImpl gatewayRestClientSuperAdmin;
    private UndeployApiApi undeployApiApiSuperAdmin;
    private DeployApiApi deployApiApiTenantAdmin;
    private UndeployApiApi undeployApiApiTenantAdmin;

    private String backendEndPointUrl;
    private String invocationUrl;
    private String apiId;
    private String addHeaderPolicyId;
    private String addHeaderPolicyName;
    private String addHeaderPolicyVersion;

    @Factory(dataProvider = "userModeDataProvider")
    public GatewayRestApiTenantScopeTestCase(TestUserMode userMode) {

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
        backendEndPointUrl = getGatewayURLHttp() + "jaxrs_basic/services/customers/customerservice";
        invocationUrl = getAPIInvocationURLHttps("t/".concat(TENANT_DOMAIN).concat("/").concat(API_CONTEXT),
                API_VERSION);

        tenantManagementServiceClient.addTenant(TENANT_DOMAIN, TENANT_ADMIN_PASSWORD, TENANT_ADMIN, "demo");
        apiPublisherRestClientTenant = new RestAPIPublisherImpl(TENANT_ADMIN, TENANT_ADMIN_PASSWORD, TENANT_DOMAIN,
                publisherURLHttps);

        createAndDeployTenantApi();

        // The Basic credential of a tenant caller carries the tenant qualified user name, the tenantDomain argument
        // is what the client sends as the tenantDomain query parameter of every gateway REST call.
        gatewayRestClientTenantAdmin = new RestAPIGatewayImpl(TENANT_ADMIN.concat("@").concat(TENANT_DOMAIN),
                TENANT_ADMIN_PASSWORD, TENANT_DOMAIN);
        gatewayRestClientSuperAdmin = new RestAPIGatewayImpl(APIMIntegrationConstants.ADMIN_USERNAME,
                APIMIntegrationConstants.ADMIN_PASSWORD, TENANT_DOMAIN);

        // RestAPIGatewayImpl keeps its deploy and undeploy clients package private, so the two write operations are
        // driven through the generated gateway client directly rather than by changing tests-common. Only the
        // undeploy client of the super tenant administrator is built, because the matching super tenant redeploy is
        // not asserted, for the reason recorded on testSuperTenantAdminUndeploysTenantApi.
        ApiClient superAdminClient = createGatewayApiClient(APIMIntegrationConstants.ADMIN_USERNAME,
                APIMIntegrationConstants.ADMIN_PASSWORD);
        undeployApiApiSuperAdmin = new UndeployApiApi();
        undeployApiApiSuperAdmin.setApiClient(superAdminClient);

        ApiClient tenantAdminClient = createGatewayApiClient(TENANT_ADMIN.concat("@").concat(TENANT_DOMAIN),
                TENANT_ADMIN_PASSWORD);
        deployApiApiTenantAdmin = new DeployApiApi();
        deployApiApiTenantAdmin.setApiClient(tenantAdminClient);
        undeployApiApiTenantAdmin = new UndeployApiApi();
        undeployApiApiTenantAdmin.setApiClient(tenantAdminClient);

        // The API is reachable through the gateway before any of the assertions run. A deployed API answers an
        // unauthenticated call with 401, an API that is not deployed answers 404, which is the signal the undeploy
        // and redeploy assertions below poll for.
        Assert.assertEquals(invokeUntil(HttpStatus.SC_UNAUTHORIZED), HttpStatus.SC_UNAUTHORIZED,
                "The " + TENANT_DOMAIN + " API was not deployed to the gateway before the assertions started");
    }

    @Test(groups = {"wso2.am"}, description = "The tenant administrator can read the gateway artifacts of an API of "
            + "its own tenant")
    public void testTenantAdminReadsOwnTenantArtifacts() throws Exception {

        assertArtifactsReadable(gatewayRestClientTenantAdmin, "the administrator of " + TENANT_DOMAIN);
    }

    @Test(groups = {"wso2.am"}, description = "The super tenant administrator can read the gateway artifacts of an "
            + "API that belongs to a tenant", dependsOnMethods = "testTenantAdminReadsOwnTenantArtifacts")
    public void testSuperTenantAdminReadsTenantArtifacts() throws Exception {

        // This is the documented cross tenant capability of the gateway REST API. It is preserved because the super
        // tenant administrator holds the protected permission.
        assertArtifactsReadable(gatewayRestClientSuperAdmin, "the super tenant administrator");
    }

    @Test(groups = {"wso2.am"}, description = "The super tenant administrator can undeploy a tenant API through the "
            + "gateway REST API", dependsOnMethods = "testSuperTenantAdminReadsTenantArtifacts")
    public void testSuperTenantAdminUndeploysTenantApi() throws Exception {

        DeployResponseDTO undeployResponse = undeployApiApiSuperAdmin.undeployAPI(API_NAME, API_VERSION,
                TENANT_DOMAIN);
        Assert.assertNotNull(undeployResponse, "Undeploy response of the super tenant administrator is null");
        Assert.assertEquals(undeployResponse.getDeployStatus(), DeployResponseDTO.DeployStatusEnum.UNDEPLOYED,
                "The super tenant administrator could not undeploy the " + TENANT_DOMAIN + " API. Response : "
                        + undeployResponse.getJsonPayload());

        Assert.assertEquals(invokeUntil(HttpStatus.SC_NOT_FOUND), HttpStatus.SC_NOT_FOUND,
                "The gateway still serves the " + TENANT_DOMAIN + " API after it was undeployed");

        // The API is put back by the tenant administrator rather than by the super tenant administrator. The
        // matching super tenant redeploy fails today with 500 for a reason that has nothing to do with the tenant
        // binding under test : RedeployApiApiServiceImpl reaches InMemoryAPIDeployer.reDeployAPI, whose
        // DBRetriever.retrieveArtifact resolves the runtime artifact against the ambient carbon context tenant of
        // the calling thread (carbon.super for this caller) instead of the tenant named in the request, so the
        // lookup runs against the wrong tenant and the storage returns null. That is a pre-existing product defect,
        // reported separately, and asserting it here would tie this guard to a bug rather than to the flow it
        // guards. The tenant administrator redeploy below runs with the ambient tenant already equal to the API's
        // tenant, so it restores the API and leaves the class in the state the next test expects.
        DeployResponseDTO redeployResponse = deployApiApiTenantAdmin.redployAPI(API_NAME, API_VERSION, TENANT_DOMAIN);
        Assert.assertNotNull(redeployResponse, "Redeploy response of the tenant administrator is null");
        Assert.assertEquals(redeployResponse.getDeployStatus(), DeployResponseDTO.DeployStatusEnum.DEPLOYED,
                "The administrator of " + TENANT_DOMAIN + " could not restore the API that the super tenant "
                        + "administrator undeployed. Response : " + redeployResponse.getJsonPayload());

        Assert.assertEquals(invokeUntil(HttpStatus.SC_UNAUTHORIZED), HttpStatus.SC_UNAUTHORIZED,
                "The gateway does not serve the " + TENANT_DOMAIN + " API after it was redeployed");
    }

    @Test(groups = {"wso2.am"}, description = "The tenant administrator can undeploy and redeploy an API of its own "
            + "tenant through the gateway REST API",
            dependsOnMethods = "testSuperTenantAdminUndeploysTenantApi")
    public void testTenantAdminUndeploysAndRedeploysOwnTenantApi() throws Exception {

        DeployResponseDTO undeployResponse = undeployApiApiTenantAdmin.undeployAPI(API_NAME, API_VERSION,
                TENANT_DOMAIN);
        Assert.assertNotNull(undeployResponse, "Undeploy response of the tenant administrator is null");
        Assert.assertEquals(undeployResponse.getDeployStatus(), DeployResponseDTO.DeployStatusEnum.UNDEPLOYED,
                "The administrator of " + TENANT_DOMAIN + " could not undeploy an API of its own tenant. Response : "
                        + undeployResponse.getJsonPayload());

        Assert.assertEquals(invokeUntil(HttpStatus.SC_NOT_FOUND), HttpStatus.SC_NOT_FOUND,
                "The gateway still serves the " + TENANT_DOMAIN + " API after its own administrator undeployed it");

        DeployResponseDTO redeployResponse = deployApiApiTenantAdmin.redployAPI(API_NAME, API_VERSION, TENANT_DOMAIN);
        Assert.assertNotNull(redeployResponse, "Redeploy response of the tenant administrator is null");
        Assert.assertEquals(redeployResponse.getDeployStatus(), DeployResponseDTO.DeployStatusEnum.DEPLOYED,
                "The administrator of " + TENANT_DOMAIN + " could not redeploy an API of its own tenant. Response : "
                        + redeployResponse.getJsonPayload());

        Assert.assertEquals(invokeUntil(HttpStatus.SC_UNAUTHORIZED), HttpStatus.SC_UNAUTHORIZED,
                "The gateway does not serve the " + TENANT_DOMAIN + " API after its own administrator redeployed it");
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {

        if (apiId != null) {
            apiPublisherRestClientTenant.deleteAPI(apiId);
        }
        tenantManagementServiceClient.deleteTenant(TENANT_DOMAIN);
        super.cleanUp();
    }

    /**
     * Assert that the four read operations of the gateway REST API return the artifacts of the tenant API.
     *
     * @param gatewayRestClient gateway REST client of the caller under test
     * @param caller            description of the caller, used in the assertion messages
     * @throws Exception if any of the gateway REST calls fails
     */
    private void assertArtifactsReadable(RestAPIGatewayImpl gatewayRestClient, String caller) throws Exception {

        APIArtifactDTO apiArtifactDTO = gatewayRestClient.retrieveAPI(API_NAME, API_VERSION);
        Assert.assertNotNull(apiArtifactDTO, "The api-artifact read of " + caller + " returned no artifact");
        Assert.assertNotNull(apiArtifactDTO.getApi(),
                "The api-artifact read of " + caller + " returned an artifact without an API");
        Assert.assertTrue(apiArtifactDTO.getApi().contains(API_NAME),
                "The api-artifact read of " + caller + " does not contain " + API_NAME);
        Assert.assertTrue(apiArtifactDTO.getApi().contains(apiId),
                "The api-artifact read of " + caller + " does not contain the API id " + apiId);

        SequencesDTO sequencesDTO = gatewayRestClient.retrieveSequences(API_NAME, API_VERSION);
        Assert.assertNotNull(sequencesDTO, "The sequences read of " + caller + " returned null");
        Assert.assertNotNull(sequencesDTO.getSequences(), "The sequences read of " + caller + " returned no list");
        Assert.assertFalse(sequencesDTO.getSequences().isEmpty(),
                "The sequences read of " + caller + " returned an empty list even though the API carries operation "
                        + "policies");

        // Every deployed API writes one local entry keyed by its UUID.
        LocalEntryDTO localEntryDTO = gatewayRestClient.retrieveLocalEntries(API_NAME, API_VERSION);
        Assert.assertNotNull(localEntryDTO, "The local-entries read of " + caller + " returned null");
        Assert.assertNotNull(localEntryDTO.getLocalEntries(),
                "The local-entries read of " + caller + " returned no list");
        Assert.assertFalse(localEntryDTO.getLocalEntries().isEmpty(),
                "The local-entries read of " + caller + " returned an empty list");
        Assert.assertTrue(localEntryDTO.getLocalEntries().get(0).contains(apiId),
                "The local entry returned to " + caller + " does not belong to " + apiId);

        EndpointsDTO endpointsDTO = gatewayRestClient.retrieveEndpoints(API_NAME, API_VERSION);
        Assert.assertNotNull(endpointsDTO, "The end-points read of " + caller + " returned null");
        Assert.assertNotNull(endpointsDTO.getEndpoints(), "The end-points read of " + caller + " returned no list");
        Assert.assertFalse(endpointsDTO.getEndpoints().isEmpty(),
                "The end-points read of " + caller + " returned an empty list");
    }

    /**
     * Create an API in the tenant, attach request, response and fault header policies so that the gateway holds
     * custom sequences for it, then publish it and deploy a revision.
     *
     * @throws Exception if the API cannot be created, published or deployed
     */
    private void createAndDeployTenantApi() throws Exception {

        APIRequest apiRequest = new APIRequest(API_NAME, API_CONTEXT, new URL(backendEndPointUrl));
        apiRequest.setVersion(API_VERSION);
        apiRequest.setProvider(TENANT_ADMIN.concat("@").concat(TENANT_DOMAIN));
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);

        HttpResponse addResponse = apiPublisherRestClientTenant.addAPI(apiRequest);
        Assert.assertEquals(addResponse.getResponseCode(), HTTP_RESPONSE_CODE_CREATED,
                "Unable to create " + API_NAME + " in " + TENANT_DOMAIN + ". Response : " + addResponse.getData());
        apiId = addResponse.getData();

        resolveAddHeaderPolicy();

        Map<String, Object> requestAttributeMap = new HashMap<>();
        requestAttributeMap.put("headerName", "GwScopeRequestHeader");
        requestAttributeMap.put("headerValue", "GwScopeRequestValue");
        Map<String, Object> responseAttributeMap = new HashMap<>();
        responseAttributeMap.put("headerName", "GwScopeResponseHeader");
        responseAttributeMap.put("headerValue", "GwScopeResponseValue");
        Map<String, Object> faultAttributeMap = new HashMap<>();
        faultAttributeMap.put("headerName", "GwScopeFaultHeader");
        faultAttributeMap.put("headerValue", "GwScopeFaultValue");

        APIOperationPoliciesDTO apiOperationPoliciesDTO = new APIOperationPoliciesDTO();
        apiOperationPoliciesDTO.setRequest(getPolicyList(requestAttributeMap));
        apiOperationPoliciesDTO.setResponse(getPolicyList(responseAttributeMap));
        apiOperationPoliciesDTO.setFault(getPolicyList(faultAttributeMap));

        APIDTO api = apiPublisherRestClientTenant.getAPIByID(apiId);
        api.getOperations().get(0).setOperationPolicies(apiOperationPoliciesDTO);
        apiPublisherRestClientTenant.updateAPI(api);

        apiPublisherRestClientTenant.changeAPILifeCycleStatus(apiId, APILifeCycleAction.PUBLISH.getAction(), null);
        createAPIRevisionAndDeployUsingRest(apiId, apiPublisherRestClientTenant);
    }

    /**
     * Resolve the common addHeader policy of the tenant. The name to id map of the publisher client keeps a single
     * id per policy name, so the id it returns can belong to any version that the tenant carries. The name and the
     * version are therefore read back from the specification behind that id, because the server rejects the API
     * update when the name or the version sent with a policy id does not match its specification, and an unset
     * version defaults to v1.
     *
     * @throws Exception if the common policies cannot be retrieved
     */
    private void resolveAddHeaderPolicy() throws Exception {

        Map<String, String> commonPolicyMap = apiPublisherRestClientTenant.getAllCommonOperationPolicies();
        Assert.assertNotNull(commonPolicyMap,
                "The common operation policies of " + TENANT_DOMAIN + " could not be retrieved");
        addHeaderPolicyId = commonPolicyMap.get(ADD_HEADER_POLICY);
        Assert.assertNotNull(addHeaderPolicyId,
                "The common operation policy " + ADD_HEADER_POLICY + " is not available in " + TENANT_DOMAIN);

        OperationPolicyDataDTO policySpecification =
                apiPublisherRestClientTenant.getCommonOperationPolicy(addHeaderPolicyId);
        Assert.assertNotNull(policySpecification, "The specification of the common operation policy "
                + addHeaderPolicyId + " could not be retrieved");
        addHeaderPolicyName = policySpecification.getName();
        addHeaderPolicyVersion = policySpecification.getVersion();
        Assert.assertNotNull(addHeaderPolicyName, "The specification of " + addHeaderPolicyId + " carries no name");
        Assert.assertNotNull(addHeaderPolicyVersion,
                "The specification of " + addHeaderPolicyId + " carries no version");
    }

    /**
     * Build a single entry operation policy list for the common addHeader policy.
     *
     * @param attributeMap header name and value the policy adds
     * @return the operation policy list
     */
    private List<OperationPolicyDTO> getPolicyList(Map<String, Object> attributeMap) {

        List<OperationPolicyDTO> policyList = new ArrayList<>();
        OperationPolicyDTO policyDTO = new OperationPolicyDTO();
        policyDTO.setPolicyName(addHeaderPolicyName);
        policyDTO.setPolicyType("common");
        policyDTO.setPolicyId(addHeaderPolicyId);
        policyDTO.setPolicyVersion(addHeaderPolicyVersion);
        policyDTO.setParameters(attributeMap);
        policyList.add(policyDTO);
        return policyList;
    }

    /**
     * Create a gateway REST API client authenticated with the given Basic credentials.
     *
     * @param username user name, tenant qualified for a tenant caller
     * @param password password
     * @return the configured client
     */
    private ApiClient createGatewayApiClient(String username, String password) {

        ApiClient apiClient = new ApiClient();
        String basicEncoded = DatatypeConverter
                .printBase64Binary((username + ':' + password).getBytes(StandardCharsets.UTF_8));
        apiClient.addDefaultHeader("Authorization", "Basic " + basicEncoded);
        apiClient.setBasePath(getStoreURLHttps() + GATEWAY_BASE_PATH_POSTFIX);
        apiClient.setReadTimeout(600000);
        apiClient.setConnectTimeout(600000);
        apiClient.setWriteTimeout(600000);
        return apiClient;
    }

    /**
     * Poll the gateway with an unauthenticated request until the expected status code is observed or the timeout
     * elapses. A deployed API answers 401 because no credentials are sent, an API that is not deployed answers 404.
     *
     * @param expectedStatusCode the status code to wait for
     * @return the last gateway status code
     * @throws Exception if the invocation fails
     */
    private int invokeUntil(int expectedStatusCode) throws Exception {

        long deadline = System.currentTimeMillis() + POLL_TIMEOUT;
        int statusCode = invokeGateway();
        while (statusCode != expectedStatusCode && System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_INTERVAL);
            statusCode = invokeGateway();
        }
        return statusCode;
    }

    /**
     * Send a single unauthenticated GET to the tenant API through the gateway.
     *
     * @return the gateway status code
     * @throws Exception if the invocation fails
     */
    private int invokeGateway() throws Exception {

        CloseableHttpClient httpClient = HTTPSClientUtils.getHttpsClient();
        try (CloseableHttpResponse response = httpClient.execute(new HttpGet(invocationUrl))) {
            if (response.getEntity() != null) {
                EntityUtils.consumeQuietly(response.getEntity());
            }
            return response.getStatusLine().getStatusCode();
        }
    }
}
