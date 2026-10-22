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
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.wso2.am.integration.tests.security;

import org.testng.annotations.AfterTest;
import org.testng.annotations.BeforeTest;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.am.integration.test.utils.base.APIManagerLifecycleBaseTest;
import org.wso2.carbon.automation.engine.context.AutomationContext;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.integration.common.utils.mgt.ServerConfigurationManager;

import java.io.File;

/**
 * Applies a single server restart shared by every test class in its testng {@code <test>} block, so the
 * classes do not each pay for their own restart. The combined deployment.toml carries the config deltas of
 * both consumers:
 * <ul>
 *   <li>{@link ResourceAccessControlTestCase}: no {@code [[resource.access_control]]} blocks, so
 *       {@code <ResourceAccessControl>} is rendered from default.json's fallback rules.</li>
 *   <li>{@link org.wso2.am.integration.tests.aiapi.GeminiAPIUnlimitedTierDisabledTestCase}:
 *       {@code [apim.throttling] enable_unlimited_tier = false}.</li>
 * </ul>
 * The config is mode-independent, so {@code @BeforeTest}/{@code @AfterTest} (once per block) is correct even
 * though both consumers run under both {@link TestUserMode#SUPER_TENANT_ADMIN} and
 * {@link TestUserMode#TENANT_ADMIN}: every {@code @Factory} instance's {@code super.init()} logs in against
 * the already-restarted server.
 */
public class AccessControlAndUnlimitedTierRestartSetup extends APIManagerLifecycleBaseTest {

    private ServerConfigurationManager serverConfigurationManager;

    @BeforeTest(alwaysRun = true)
    public void setEnvironment() throws Exception {
        superTenantKeyManagerContext = new AutomationContext(APIMIntegrationConstants.AM_PRODUCT_GROUP_NAME,
                APIMIntegrationConstants.AM_KEY_MANAGER_INSTANCE, TestUserMode.SUPER_TENANT_ADMIN);
        serverConfigurationManager = new ServerConfigurationManager(superTenantKeyManagerContext);
        serverConfigurationManager.applyConfiguration(new File(
                getAMResourceLocation() + File.separator + "configFiles" + File.separator
                        + "accessControlAndUnlimitedTier" + File.separator + "deployment.toml"));
    }

    @AfterTest(alwaysRun = true)
    public void restore() throws Exception {
        if (serverConfigurationManager != null) {
            serverConfigurationManager.restoreToLastConfiguration();
        }
    }
}
