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

package org.wso2.am.integration.tests.gatewayPolicy;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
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
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIOperationPoliciesDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.GatewayPolicyDeploymentDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.GatewayPolicyMappingInfoDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.GatewayPolicyMappingsDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.OperationPolicyDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.OperationPolicyDataDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.Constants;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Covers the deployment and the undeployment of a gateway policy mapping in the organization of the running user
 * mode, including the super tenant and a tenant.
 * <p>
 * Gateway policy deployment carries the organization of the policy mapping all the way into the gateway, so a tenant
 * deployment is the flow that breaks first if the organization carried by the deployment event stops matching the
 * caller. The effect of the deployed policy is observed on a real gateway invocation, not only on the REST response,
 * so a mapping that is accepted by the control plane but never reaches the gateway also fails the test.
 * <p>
 * The existing {@code GatewayPolicyTestCase} is left untouched. It is super tenant only, is not registered in any
 * suite, and its "second mapping in the same gateway" assertion expects 400 while the current handler silently drops
 * the duplicate deployment, so simply adding a factory to it would not have produced a passing tenant run.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class GatewayPolicyTenantTestCase extends APIManagerLifecycleBaseTest {

    private static final String API_NAME = "GatewayPolicyTenantAPI";
    private static final String API_CONTEXT = "gatewayPolicyTenantAPI";
    private static final String APPLICATION_NAME = "GatewayPolicyTenantApp";
    private static final String BACKEND_END_POINT_POSTFIX = "xmlapi";
    private static final String ADD_HEADER_POLICY = "addHeader";
    private static final String POLICY_HEADER_NAME = "TenantGatewayPolicyHeader";
    private static final String POLICY_HEADER_VALUE = "TenantGatewayPolicyValue";
    private static final String POLICY_MAPPING_NAME = "Tenant_Policy_Mapping";

    private static final int POLL_ATTEMPTS = 15;
    private static final long POLL_INTERVAL = 3000L;

    private String applicationId;
    private String apiId;
    private String gatewayPolicyId;
    private String accessToken;
    private String invocationUrl;
    private String addHeaderPolicyId;
    private String addHeaderPolicyName;
    private String addHeaderPolicyVersion;
    private boolean policyDeployed;

    @Factory(dataProvider = "userModeDataProvider")
    public GatewayPolicyTenantTestCase(TestUserMode userMode) {

        this.userMode = userMode;
    }

    @DataProvider
    public static Object[][] userModeDataProvider() {

        return new Object[][]{new Object[]{TestUserMode.SUPER_TENANT_ADMIN},
                new Object[]{TestUserMode.TENANT_ADMIN},
        };
    }

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {

        super.init(userMode);
        invocationUrl = getAPIInvocationURLHttp(API_CONTEXT, API_VERSION_1_0_0);

        HttpResponse applicationResponse = restAPIStore.createApplication(APPLICATION_NAME,
                "Application of the gateway policy tenant test", APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED,
                ApplicationDTO.TokenTypeEnum.JWT);
        applicationId = applicationResponse.getData();
        resolveAddHeaderPolicy();

        // The backend is the synapse test API of the super tenant, which is reachable from every user mode.
        String apiEndPointUrl = getSuperTenantAPIInvocationURLHttp(BACKEND_END_POINT_POSTFIX, API_VERSION_1_0_0);
        APIRequest apiRequest = new APIRequest(API_NAME, API_CONTEXT, new URL(apiEndPointUrl));
        apiRequest.setVersion(API_VERSION_1_0_0);
        apiRequest.setProvider(user.getUserName());
        apiRequest.setTiersCollection(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiRequest.setTier(APIMIntegrationConstants.API_TIER.UNLIMITED);
        apiId = createPublishAndSubscribeToAPIUsingRest(apiRequest, restAPIPublisher, restAPIStore, applicationId,
                APIMIntegrationConstants.API_TIER.UNLIMITED);

        List<String> grantTypes = new ArrayList<>();
        grantTypes.add("client_credentials");
        ApplicationKeyDTO applicationKeyDTO = restAPIStore.generateKeys(applicationId, "3600", null,
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, null, grantTypes);
        Assert.assertNotNull(applicationKeyDTO.getToken(), "Application keys were not generated for "
                + APPLICATION_NAME);
        accessToken = applicationKeyDTO.getToken().getAccessToken();

        // The subscription and the key mapping reach the gateway asynchronously, so wait for the first successful
        // invocation before any of the policy assertions start polling for the header.
        Assert.assertEquals(pollForInvocationSuccess(), HTTP_RESPONSE_CODE_OK,
                "The gateway does not serve " + API_NAME + " in " + getContextOrganization()
                        + " before the gateway policy assertions start");
    }

    /**
     * Invoke the API through the gateway until it answers 200 or the attempts run out.
     *
     * @return the last gateway status code
     * @throws Exception if the invocation fails
     */
    private int pollForInvocationSuccess() throws Exception {

        int statusCode = invokeGateway().getStatusLine().getStatusCode();
        for (int attempt = 1; attempt < POLL_ATTEMPTS && statusCode != HTTP_RESPONSE_CODE_OK; attempt++) {
            Thread.sleep(POLL_INTERVAL);
            statusCode = invokeGateway().getStatusLine().getStatusCode();
        }
        return statusCode;
    }

    @Test(groups = {"wso2.am"}, description = "The API answers without the gateway policy header before any policy "
            + "mapping is deployed")
    public void testInvocationBeforeGatewayPolicyDeployment() throws Exception {

        String headerValue = invokeAndReadPolicyHeader();
        Assert.assertNull(headerValue, "The gateway policy header is already present before the policy mapping was "
                + "deployed in " + getContextOrganization());
    }

    @Test(groups = {"wso2.am"}, description = "A gateway policy mapping can be created in the organization of the "
            + "running user mode", dependsOnMethods = "testInvocationBeforeGatewayPolicyDeployment")
    public void testAddGatewayPolicyMapping() {

        Assert.assertNotNull(addHeaderPolicyId,
                "The common operation policy " + ADD_HEADER_POLICY + " is not available in " + getContextOrganization());

        Map<String, Object> attributeMap = new HashMap<>();
        attributeMap.put("headerName", POLICY_HEADER_NAME);
        attributeMap.put("headerValue", POLICY_HEADER_VALUE);

        APIOperationPoliciesDTO apiOperationPoliciesDTO = new APIOperationPoliciesDTO();
        apiOperationPoliciesDTO.setResponse(getPolicyList(attributeMap));

        GatewayPolicyMappingsDTO policyMapping = new GatewayPolicyMappingsDTO();
        policyMapping.setDisplayName(POLICY_MAPPING_NAME);
        policyMapping.setDescription("Gateway policy mapping of the gateway policy tenant test");
        policyMapping.setPolicyMapping(apiOperationPoliciesDTO);

        HttpResponse addPolicyResponse = restAPIPublisher.addGatewayPolicy(policyMapping);
        Assert.assertEquals(addPolicyResponse.getResponseCode(), HTTP_RESPONSE_CODE_CREATED,
                "Unable to add a gateway policy mapping in " + getContextOrganization() + ". Response : "
                        + addPolicyResponse.getData());
        GatewayPolicyMappingInfoDTO policyMappingInfoDTO = new Gson().fromJson(addPolicyResponse.getData(),
                GatewayPolicyMappingInfoDTO.class);
        gatewayPolicyId = policyMappingInfoDTO.getId();
        Assert.assertNotNull(gatewayPolicyId, "The id of the created gateway policy mapping is null");
    }

    @Test(groups = {"wso2.am"}, description = "The gateway policy mapping can be deployed and its effect is visible "
            + "on a gateway invocation", dependsOnMethods = "testAddGatewayPolicyMapping")
    public void testDeployGatewayPolicyMapping() throws Exception {

        HttpResponse deployPolicyResponse = restAPIPublisher.deployGatewayPolicy(gatewayPolicyId,
                buildDeploymentList(true));
        Assert.assertEquals(deployPolicyResponse.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "Unable to deploy the gateway policy mapping in " + getContextOrganization() + ". Response : "
                        + deployPolicyResponse.getData());
        policyDeployed = true;
        List<GatewayPolicyDeploymentDTO> deployedList = new Gson().fromJson(deployPolicyResponse.getData(),
                new TypeToken<List<GatewayPolicyDeploymentDTO>>() { }.getType());
        Assert.assertNotNull(deployedList, "The gateway policy deployment response carries no deployment list");
        Assert.assertFalse(deployedList.isEmpty(),
                "The gateway policy mapping was not deployed to any gateway in " + getContextOrganization());
        Assert.assertEquals(deployedList.get(0).getMappingUUID(), gatewayPolicyId,
                "The deployment response refers to a different policy mapping");

        String headerValue = pollForPolicyHeader(POLICY_HEADER_VALUE);
        Assert.assertEquals(headerValue, POLICY_HEADER_VALUE,
                "The gateway policy deployed in " + getContextOrganization() + " has no effect on the gateway "
                        + "response");
    }

    @Test(groups = {"wso2.am"}, description = "Undeploying the gateway policy mapping removes its effect from the "
            + "gateway response", dependsOnMethods = "testDeployGatewayPolicyMapping")
    public void testUndeployGatewayPolicyMapping() throws Exception {

        HttpResponse undeployPolicyResponse = restAPIPublisher.deployGatewayPolicy(gatewayPolicyId,
                buildDeploymentList(false));
        Assert.assertEquals(undeployPolicyResponse.getResponseCode(), HTTP_RESPONSE_CODE_OK,
                "Unable to undeploy the gateway policy mapping in " + getContextOrganization() + ". Response : "
                        + undeployPolicyResponse.getData());
        policyDeployed = false;

        String headerValue = pollForPolicyHeader(null);
        Assert.assertNull(headerValue, "The gateway policy of " + getContextOrganization() + " still affects the "
                + "gateway response after it was undeployed");
    }

    @AfterClass(alwaysRun = true)
    public void cleanUpArtifacts() throws Exception {

        if (gatewayPolicyId != null) {
            if (policyDeployed) {
                restAPIPublisher.deployGatewayPolicy(gatewayPolicyId, buildDeploymentList(false));
            }
            restAPIPublisher.deleteGatewayPolicy(gatewayPolicyId);
        }
        if (applicationId != null) {
            restAPIStore.deleteApplication(applicationId);
        }
        if (apiId != null) {
            undeployAndDeleteAPIRevisionsUsingRest(apiId, restAPIPublisher);
            restAPIPublisher.deleteAPI(apiId);
        }
        super.cleanUp();
    }

    /**
     * Build a single gateway deployment entry for the default gateway environment.
     *
     * @param deploy true to deploy, false to undeploy
     * @return the deployment list
     */
    private List<GatewayPolicyDeploymentDTO> buildDeploymentList(boolean deploy) {

        List<GatewayPolicyDeploymentDTO> deploymentList = new ArrayList<>();
        GatewayPolicyDeploymentDTO deploymentDTO = new GatewayPolicyDeploymentDTO();
        deploymentDTO.setGatewayLabel(Constants.GATEWAY_ENVIRONMENT);
        deploymentDTO.setGatewayDeployment(deploy);
        deploymentList.add(deploymentDTO);
        return deploymentList;
    }

    /**
     * Resolve the common addHeader policy of the running organization. The name to id map of the publisher client
     * keeps a single id per policy name, so the id it returns can belong to any version that the organization
     * carries. The name and the version are therefore read back from the specification behind that id, because the
     * server rejects the mapping when the name or the version sent with a policy id does not match its
     * specification, and an unset version defaults to v1.
     *
     * @throws Exception if the common policies cannot be retrieved
     */
    private void resolveAddHeaderPolicy() throws Exception {

        Map<String, String> commonPolicyMap = restAPIPublisher.getAllCommonOperationPolicies();
        Assert.assertNotNull(commonPolicyMap, "The common operation policies of " + getContextOrganization()
                + " could not be retrieved");
        addHeaderPolicyId = commonPolicyMap.get(ADD_HEADER_POLICY);
        Assert.assertNotNull(addHeaderPolicyId, "The common operation policy " + ADD_HEADER_POLICY
                + " is not available in " + getContextOrganization());

        OperationPolicyDataDTO policySpecification = restAPIPublisher.getCommonOperationPolicy(addHeaderPolicyId);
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
        policyDTO.setPolicyVersion(addHeaderPolicyVersion);
        policyDTO.setPolicyId(addHeaderPolicyId);
        policyDTO.setParameters(attributeMap);
        policyList.add(policyDTO);
        return policyList;
    }

    /**
     * Invoke the API through the gateway until the policy header carries the expected value, or the attempts run out.
     *
     * @param expectedValue the header value to wait for, {@code null} to wait for the header to disappear
     * @return the last observed header value, {@code null} when the header was absent
     * @throws Exception if the invocation fails
     */
    private String pollForPolicyHeader(String expectedValue) throws Exception {

        String headerValue = invokeAndReadPolicyHeader();
        for (int attempt = 1; attempt < POLL_ATTEMPTS; attempt++) {
            if (expectedValue == null ? headerValue == null : expectedValue.equals(headerValue)) {
                return headerValue;
            }
            Thread.sleep(POLL_INTERVAL);
            headerValue = invokeAndReadPolicyHeader();
        }
        return headerValue;
    }

    /**
     * Invoke the API through the gateway once and return the value of the header the gateway policy adds.
     *
     * @return the header value, {@code null} when the header is absent
     * @throws Exception if the invocation fails
     */
    private String invokeAndReadPolicyHeader() throws Exception {

        try (CloseableHttpResponse response = invokeGateway()) {
            Assert.assertEquals(response.getStatusLine().getStatusCode(), HTTP_RESPONSE_CODE_OK,
                    "The gateway invocation of " + API_NAME + " in " + getContextOrganization() + " failed");
            if (response.getHeaders(POLICY_HEADER_NAME).length == 0) {
                return null;
            }
            return response.getHeaders(POLICY_HEADER_NAME)[0].getValue();
        }
    }

    /**
     * Send a single subscribed invocation of the API through the gateway.
     *
     * @return the gateway response, with its entity already consumed
     * @throws Exception if the invocation fails
     */
    private CloseableHttpResponse invokeGateway() throws Exception {

        CloseableHttpClient httpClient = HTTPSClientUtils.getHttpsClient();
        HttpGet request = new HttpGet(invocationUrl);
        request.setHeader("Authorization", "Bearer " + accessToken);
        CloseableHttpResponse response = httpClient.execute(request);
        if (response.getEntity() != null) {
            EntityUtils.consumeQuietly(response.getEntity());
        }
        return response;
    }

    /**
     * The organization of the running user mode, used in the assertion messages.
     *
     * @return the tenant domain of the context user
     */
    private String getContextOrganization() {

        return user.getUserDomain();
    }
}
