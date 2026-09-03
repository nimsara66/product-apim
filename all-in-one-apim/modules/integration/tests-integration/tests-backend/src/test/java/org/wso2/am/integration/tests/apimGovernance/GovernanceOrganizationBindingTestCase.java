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

package org.wso2.am.integration.tests.apimGovernance;

import org.apache.http.HttpStatus;
import org.testng.Assert;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.governance.ApiResponse;
import org.wso2.am.integration.clients.governance.api.dto.APIMGovernancePolicyListDTO;
import org.wso2.am.integration.clients.governance.api.dto.RulesetListDTO;
import org.wso2.am.integration.test.impl.RestAPIGovernanceImpl;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.carbon.automation.engine.annotations.ExecutionEnvironment;
import org.wso2.carbon.automation.engine.annotations.SetEnvironment;
import org.wso2.carbon.automation.engine.context.TestUserMode;

/**
 * Covers the organization the governance REST API acts on when the caller names it explicitly through the
 * X-WSO2-Tenant header.
 * <p>
 * The governance web application is the only one of the REST applications that honours that header, so the
 * organization it resolves can differ from the caller's own tenant. The two reads asserted here are the ones that
 * stay allowed once the resolved organization is required to belong to the caller : any caller naming its own
 * organization, and a super tenant caller naming another organization. A tenant caller naming a foreign organization
 * is not asserted, because that is the behaviour the binding changes.
 */
@SetEnvironment(executionEnvironments = {ExecutionEnvironment.STANDALONE})
public class GovernanceOrganizationBindingTestCase extends APIMIntegrationBaseTest {

    private String contextTenantDomain;
    private RestAPIGovernanceImpl governanceWithOwnOrganizationHeader;
    private RestAPIGovernanceImpl superTenantGovernanceWithContextOrganizationHeader;

    @Factory(dataProvider = "userModeDataProvider")
    public GovernanceOrganizationBindingTestCase(TestUserMode userMode) {

        this.userMode = userMode;
    }

    @DataProvider
    public static Object[][] userModeDataProvider() {

        return new Object[][]{
                {TestUserMode.SUPER_TENANT_ADMIN},
                {TestUserMode.TENANT_ADMIN},
        };
    }

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {

        super.init(userMode);
        contextTenantDomain = keyManagerContext.getContextTenant().getDomain();

        // A separate client is used for each header combination so that the inherited restAPIGovernance keeps
        // sending no header at all, which is the baseline the first test asserts.
        governanceWithOwnOrganizationHeader = new RestAPIGovernanceImpl(user.getUserNameWithoutDomain(),
                user.getPassword(), contextTenantDomain, publisherURLHttps);
        governanceWithOwnOrganizationHeader.apiGovernanceClient.addDefaultHeader("X-WSO2-Tenant",
                contextTenantDomain);

        superTenantGovernanceWithContextOrganizationHeader = new RestAPIGovernanceImpl(
                APIMIntegrationConstants.ADMIN_USERNAME, APIMIntegrationConstants.ADMIN_PASSWORD,
                APIMIntegrationConstants.SUPER_TENANT_DOMAIN, publisherURLHttps);
        superTenantGovernanceWithContextOrganizationHeader.apiGovernanceClient.addDefaultHeader("X-WSO2-Tenant",
                contextTenantDomain);
    }

    @Test(groups = {"wso2.am"}, description = "Governance reads without an organization header fall back to the "
            + "caller's own organization")
    public void testGovernanceReadsWithoutOrganizationHeader() throws Exception {

        ApiResponse<RulesetListDTO> rulesets = restAPIGovernance.getRulesets(10, 0, "");
        Assert.assertEquals(rulesets.getStatusCode(), HttpStatus.SC_OK,
                "The context user cannot list the governance rulesets of " + contextTenantDomain
                        + " without an organization header");

        ApiResponse<APIMGovernancePolicyListDTO> policies = restAPIGovernance.getPolicies(10, 0, "");
        Assert.assertEquals(policies.getStatusCode(), HttpStatus.SC_OK,
                "The context user cannot list the governance policies of " + contextTenantDomain
                        + " without an organization header");
    }

    @Test(groups = {"wso2.am"}, description = "Governance reads naming the caller's own organization are allowed")
    public void testGovernanceReadsWithOwnOrganizationHeader() throws Exception {

        // The organization comparison is case insensitive and the header carries exactly the caller's own tenant
        // domain, so this is the allowed branch of the organization binding.
        ApiResponse<RulesetListDTO> rulesets = governanceWithOwnOrganizationHeader.getRulesets(10, 0, "");
        Assert.assertEquals(rulesets.getStatusCode(), HttpStatus.SC_OK,
                "The context user cannot list the governance rulesets of " + contextTenantDomain
                        + " while naming its own organization");

        ApiResponse<APIMGovernancePolicyListDTO> policies = governanceWithOwnOrganizationHeader.getPolicies(10, 0, "");
        Assert.assertEquals(policies.getStatusCode(), HttpStatus.SC_OK,
                "The context user cannot list the governance policies of " + contextTenantDomain
                        + " while naming its own organization");
    }

    @Test(groups = {"wso2.am"}, description = "A super tenant caller can read the governance artifacts of the "
            + "organization it names")
    public void testGovernanceReadsBySuperTenantCallerNamingAnotherOrganization() throws Exception {

        // A super tenant caller keeps the cross organization read. In the super tenant run this is the same
        // organization, in the tenant run it is the cross organization case the binding deliberately keeps open.
        ApiResponse<RulesetListDTO> rulesets =
                superTenantGovernanceWithContextOrganizationHeader.getRulesets(10, 0, "");
        Assert.assertEquals(rulesets.getStatusCode(), HttpStatus.SC_OK,
                "A super tenant caller cannot list the governance rulesets of " + contextTenantDomain);

        ApiResponse<APIMGovernancePolicyListDTO> policies =
                superTenantGovernanceWithContextOrganizationHeader.getPolicies(10, 0, "");
        Assert.assertEquals(policies.getStatusCode(), HttpStatus.SC_OK,
                "A super tenant caller cannot list the governance policies of " + contextTenantDomain);
    }
}
