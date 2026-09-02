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

package org.wso2.am.integration.tests.other;

import org.apache.http.HttpStatus;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.publisher.api.ApiException;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.carbon.automation.engine.context.TestUserMode;

import java.io.File;

/**
 * Integration tests for the definition-gate of the outbound network access-control policy: a remote reference
 * embedded in a submitted OpenAPI / Swagger definition, or a nested WSDL {@code xsd:import}, whose host resolves
 * to a loopback/private address is rejected before any outbound fetch. Runs under
 * {@link SafeRefResolutionTestSuite}, which applies the private-block policy (deny + block_private_network_access)
 * before this class runs.
 *
 * <p>All scenarios are negatives that block purely on the embedded reference (HTTP 400, "could not be resolved");
 * they need no endpoint, so nothing is fetched. The definition-gate entry points that require a reachable
 * backend or a pre-created API (update-swagger, MCP-from-OpenAPI, allow-mode positives) are covered by the
 * integration-v2 suite, which has the in-network node fixtures this framework lacks.
 */
public class SafeRefResolutionTestCase extends APIMIntegrationBaseTest {

    private static final String RES = "safeRefResources" + File.separator;

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {
        super.init(TestUserMode.SUPER_TENANT_ADMIN);
    }

    @Test(groups = {"wso2.am"}, description = "Definition gate: loopback $ref in an OAS 3.0 definition is rejected")
    public void testLoopbackRefInOAS30DefinitionRejected() {
        assertDefinitionRefBlocked("oas30_loopback_ref.json");
    }

    @Test(groups = {"wso2.am"}, description = "Definition gate: loopback $ref in an OAS 3.1 definition is rejected",
            dependsOnMethods = "testLoopbackRefInOAS30DefinitionRejected")
    public void testLoopbackRefInOAS31DefinitionRejected() {
        assertDefinitionRefBlocked("oas31_loopback_ref.json");
    }

    @Test(groups = {"wso2.am"}, description = "Definition gate: loopback $ref in a Swagger 2.0 definition is rejected",
            dependsOnMethods = "testLoopbackRefInOAS31DefinitionRejected")
    public void testLoopbackRefInSwagger20DefinitionRejected() {
        assertDefinitionRefBlocked("swagger20_loopback_ref.json");
    }

    @Test(groups = {"wso2.am"},
            description = "Definition gate: nested WSDL xsd:import via a loopback host is rejected",
            dependsOnMethods = "testLoopbackRefInSwagger20DefinitionRejected")
    public void testNestedWSDLImportViaLoopbackRejected() {
        assertWsdlArchiveBlocked("wsdl_nested_loopback.zip", "SafeRefWsdlLoopback", "/saferefwsdlloopback");
    }

    @Test(groups = {"wso2.am"},
            description = "Definition gate: nested WSDL xsd:import via path traversal is rejected",
            dependsOnMethods = "testNestedWSDLImportViaLoopbackRejected")
    public void testNestedWSDLImportViaTraversalRejected() {
        assertWsdlArchiveBlocked("wsdl_nested_traversal.zip", "SafeRefWsdlTraversal", "/saferefwsdltraversal");
    }

    private void assertDefinitionRefBlocked(String definitionFile) {
        File file = new File(getAMResourceLocation() + File.separator + RES + definitionFile);
        try {
            restAPIPublisher.validateOASDefinitionByFile(file);
            Assert.fail("Expected ApiException for a loopback reference in " + definitionFile);
        } catch (ApiException e) {
            assertBlocked(e, "validate " + definitionFile);
        }
    }

    private void assertWsdlArchiveBlocked(String archive, String name, String context) {
        File wsdlArchive = new File(getAMResourceLocation() + File.separator + RES + archive);
        String props = "{\"name\":\"" + name + "\",\"context\":\"" + context + "\","
                + "\"version\":\"1.0.0\",\"provider\":\"" + user.getUserName() + "\"}";
        try {
            restAPIPublisher.importWSDLSchemaDefinition(wsdlArchive, null, props, "SOAP");
            Assert.fail("Expected ApiException for nested WSDL import from " + archive);
        } catch (ApiException e) {
            assertBlocked(e, "WSDL import " + archive);
        }
    }

    private void assertBlocked(ApiException e, String surface) {
        Assert.assertEquals(e.getCode(), HttpStatus.SC_BAD_REQUEST,
                "Expected HTTP 400 for a blocked remote reference on " + surface);
        Assert.assertTrue(e.getResponseBody() != null && e.getResponseBody().contains("could not be resolved"),
                "Expected the host-validation block error on " + surface + ", got: " + e.getResponseBody());
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {
        super.cleanUp();
    }
}
