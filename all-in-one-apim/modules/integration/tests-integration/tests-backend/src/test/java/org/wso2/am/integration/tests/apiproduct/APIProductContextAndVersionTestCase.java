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

import org.apache.http.HttpStatus;
import org.json.JSONObject;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.clients.publisher.api.ApiException;
import org.wso2.am.integration.clients.publisher.api.ApiResponse;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIProductDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.ApplicationKeyGenerateRequestDTO;
import org.wso2.am.integration.test.impl.ApiProductTestHelper;
import org.wso2.am.integration.test.impl.DtoFactory;
import org.wso2.am.integration.test.impl.RestAPIGatewayImpl;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.am.integration.test.utils.base.APIMIntegrationConstants;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.wso2.am.integration.test.impl.ApiProductTestHelper.AUTH_TYPE_NONE;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.AUTH_TYPE_SECURED;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.MISSING_CREDENTIALS;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.assertInvocationError;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.assertInvocationStatus;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.createOperation;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.editExportedAPIProduct;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.getErrorCode;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.getValidationErrorCode;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.selectResources;
import static org.wso2.am.integration.test.impl.ApiProductTestHelper.waitForGatewayAPIInfo;

/**
 * Tests the context and version of API Products:
 * <ul>
 *     <li>An API Product created without a version gets version 1.0.0 and a context with that version, so it can be
 *     invoked, and a duplicate is rejected. A blank version is rejected.</li>
 *     <li>Updating an API Product doesn't change its context or version, whatever the request has, and a version
 *     first context is kept. A blank context or version is rejected.</li>
 *     <li>Importing an API Product over an existing one doesn't change its context or version, and a new API Product
 *     imported without a version gets version 1.0.0.</li>
 * </ul>
 * Every API Product is built from an API with a secured resource, /secured, and an unauthenticated resource, /open.
 */
public class APIProductContextAndVersionTestCase extends APIMIntegrationBaseTest {

    private static final String UNLIMITED = APIMIntegrationConstants.API_TIER.UNLIMITED;
    private static final String VERSION = "1.0.0";
    private static final String NEW_VERSION = "2.0.0";
    private static final String NO_VERSION_CONTEXT = "/productcontextnoversion";
    private static final String IMPORT_CONTEXT = "/productcontextimport";
    private static final String IMPORT_NEW_CONTEXT = "/productcontextimportnew";
    private static final String NO_VERSION_PRODUCT_NAME = "ProductContextNoVersion";
    private static final String IMPORT_PRODUCT_NAME = "ProductContextImport";
    private static final String IMPORT_NEW_PRODUCT_NAME = "ProductContextImportNew";
    private static final String BLANK_VERSION_PRODUCT_NAME = "ProductContextBlankVersion";
    private static final String VERSION_FIRST_PRODUCT_NAME = "ProductContextVersionFirst";
    private static final String VERSION_FIRST_CONTEXT = "/productcontextversionfirst";
    private static final String VERSION_FIRST_VERSION = "3.0.0";
    private static final String UPDATE_PRODUCT_NAME = "ProductContextUpdate";
    private static final String API_NAME = "ProductContextVersionAPI";
    private static final String APPLICATION_NAME = "ProductContextVersionApp";
    private static final String IMPORT_DESCRIPTION = "Imported without a version";
    /** Error code of a request for an API Product whose name and version already exist. */
    private static final String ALREADY_EXISTS = "900300";

    private ApiProductTestHelper apiProductTestHelper;
    private RestAPIGatewayImpl restAPIGateway;
    private APIDTO api;
    private String applicationId;
    private String accessToken;
    private String updateContext;
    private String noVersionProductId;
    private String updateProductId;
    private String updateProductContext;
    private APIProductDTO importProduct;
    private File importArchive;

    @Factory(dataProvider = "userModeDataProvider")
    public APIProductContextAndVersionTestCase(TestUserMode userMode) {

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
        // The tenant tests call this context without the tenant prefix, so it must not match a super tenant context.
        updateContext = "/productcontextupdate" + (isSuperTenant() ? "" : "tenant");
        cleanUpArtifacts();

        api = apiProductTestHelper.createAPI(API_NAME, "productcontextversionapi",
                gatewayUrlsWrk.getWebAppURLNhttp() + "response/", user.getUserName(), Arrays.asList(
                        createOperation("/secured", AUTH_TYPE_SECURED, UNLIMITED),
                        createOperation("/open", AUTH_TYPE_NONE, UNLIMITED)));
        applicationId = restAPIStore.addApplication(APPLICATION_NAME,
                APIMIntegrationConstants.APPLICATION_TIER.UNLIMITED, "", "").getApplicationId();
        accessToken = restAPIStore.generateKeys(applicationId, "3600", null,
                ApplicationKeyGenerateRequestDTO.KeyTypeEnum.PRODUCTION, null,
                Collections.singletonList(APIMIntegrationConstants.GRANT_TYPE.CLIENT_CREDENTIAL))
                .getToken().getAccessToken();
    }

    @Test(groups = {"wso2.am"}, description = "An API Product created without a version gets version 1.0.0, a "
            + "context with that version, and can be invoked")
    public void testAPIProductWithoutVersionCanBeInvoked() throws Exception {

        APIProductDTO product = createProduct(NO_VERSION_PRODUCT_NAME, NO_VERSION_CONTEXT, null);
        noVersionProductId = product.getId();
        Assert.assertEquals(product.getVersion(), VERSION);
        apiProductTestHelper.createAndDeployAPIProductRevision(noVersionProductId);
        publishAndSubscribe(noVersionProductId);

        String expectedContext = resolvedContext(NO_VERSION_CONTEXT, VERSION);
        Assert.assertEquals(restAPIStore.getAPI(noVersionProductId).getContext(), expectedContext,
                "Developer Portal context");
        Assert.assertEquals(waitForGatewayAPIInfo(restAPIGateway, noVersionProductId, Objects::nonNull)
                .getContext(), expectedContext, "Gateway context");
        assertInvocationStatus(productUrl(NO_VERSION_CONTEXT, VERSION, "/open"), noCredentials(), HttpStatus.SC_OK);
        assertInvocationStatus(productUrl(NO_VERSION_CONTEXT, VERSION, "/secured"), bearer(), HttpStatus.SC_OK);
        assertInvocationError(productUrl(NO_VERSION_CONTEXT, VERSION, "/secured"), noCredentials(),
                HttpStatus.SC_UNAUTHORIZED, MISSING_CREDENTIALS);
        // The API Product is the default version, so it is also served on the route without a version.
        assertInvocationStatus(getAPIInvocationURLHttps(NO_VERSION_CONTEXT.substring(1)) + "/open", noCredentials(),
                HttpStatus.SC_OK);
        if (!isSuperTenant()) {
            assertInvocationStatus(productUrl(NO_VERSION_CONTEXT, VERSION, "/open")
                    .replace("/t/" + user.getUserDomain(), ""), noCredentials(), HttpStatus.SC_NOT_FOUND);
        }
    }

    @Test(groups = {"wso2.am"}, description = "Creating an API Product with the name of an existing one is "
            + "rejected with 409, with or without a version and on another context, and a blank version is rejected "
            + "with 400", dependsOnMethods = "testAPIProductWithoutVersionCanBeInvoked")
    public void testDuplicateAPIProductIsRejected() throws Exception {

        // On another context, the conflict can only be the name and version. The error code tells a name and version
        // conflict from a context conflict, so a version 1.0.0 conflict proves the API Product is version 1.0.0.
        String[][] duplicates = {{NO_VERSION_CONTEXT, null}, {NO_VERSION_CONTEXT, VERSION},
                {NO_VERSION_CONTEXT + "other", null}};
        for (String[] duplicate : duplicates) {
            assertCreateRejected(NO_VERSION_PRODUCT_NAME, duplicate[0], duplicate[1], HttpStatus.SC_CONFLICT,
                    ALREADY_EXISTS);
        }
        assertCreateRejected(BLANK_VERSION_PRODUCT_NAME, "/productcontextblankversion", "",
                HttpStatus.SC_BAD_REQUEST, "400_version");
    }

    @Test(groups = {"wso2.am"}, description = "A new version of an API Product created without a version can be "
            + "invoked, and so can the original", dependsOnMethods = "testAPIProductWithoutVersionCanBeInvoked")
    public void testNewVersionOfAPIProductCreatedWithoutVersion() throws Exception {

        String copyId = apiProductTestHelper.copyAPIProduct(NEW_VERSION, noVersionProductId);
        Assert.assertEquals(restAPIPublisher.getApiProduct(copyId).getVersion(), NEW_VERSION);
        apiProductTestHelper.createAndDeployAPIProductRevision(copyId);
        apiProductTestHelper.publishAPIProduct(copyId);
        Assert.assertEquals(waitForGatewayAPIInfo(restAPIGateway, copyId, Objects::nonNull).getContext(),
                resolvedContext(NO_VERSION_CONTEXT, NEW_VERSION));
        assertInvocationStatus(productUrl(NO_VERSION_CONTEXT, NEW_VERSION, "/open"), noCredentials(),
                HttpStatus.SC_OK);
        assertInvocationStatus(productUrl(NO_VERSION_CONTEXT, VERSION, "/open"), noCredentials(), HttpStatus.SC_OK);
    }

    @Test(groups = {"wso2.am"}, description = "Updating an API Product ignores the context in the request: a "
            + "changed, version first, unprefixed or missing context")
    public void testAPIProductUpdateIgnoresContext() throws Exception {

        APIProductDTO product = createProduct(UPDATE_PRODUCT_NAME, updateContext, NEW_VERSION);
        updateProductId = product.getId();
        updateProductContext = product.getContext();
        apiProductTestHelper.createAndDeployAPIProductRevision(updateProductId);
        publishAndSubscribe(updateProductId);

        // The unprefixed context is the same as the stored context in the super tenant. The client leaves a null
        // context out of the request, so null is an update without a context.
        for (String context : new String[]{"/productcontextupdated", "/productcontextmoved/{version}",
                "/{version}" + updateContext, updateContext, null}) {
            product = restAPIPublisher.getApiProduct(updateProductId);
            product.setContext(context);
            Assert.assertEquals(restAPIPublisher.updateAPIProduct(product).getStatusCode(), HttpStatus.SC_OK,
                    "Update with context " + context);
            assertContextAndVersionUnchanged("Update with context " + context);
        }

        // A context set to JSON null.
        JSONObject body = new JSONObject(restAPIPublisher.apiPublisherClient.getJSON()
                .serialize(restAPIPublisher.getApiProduct(updateProductId)));
        body.put("context", JSONObject.NULL);
        HttpResponse response = restAPIPublisher.updateAPIProduct(updateProductId, body.toString());
        Assert.assertEquals(response.getResponseCode(), HttpStatus.SC_OK,
                "Update with a null context: " + response.getData());
        assertContextAndVersionUnchanged("Update with a null context");

        // A blank context isn't a missing one.
        product = restAPIPublisher.getApiProduct(updateProductId);
        product.setContext("");
        assertUpdateRejected(product, "Update with a blank context", "400_context");
        assertContextAndVersionUnchanged("Update with a blank context");
    }

    @Test(groups = {"wso2.am"}, description = "Updating an API Product without a version, or with another version, "
            + "keeps the stored version and context", dependsOnMethods = "testAPIProductUpdateIgnoresContext")
    public void testAPIProductUpdateKeepsStoredVersion() throws Exception {

        for (String version : new String[]{null, "9.9.9"}) {
            APIProductDTO product = restAPIPublisher.getApiProduct(updateProductId);
            product.setVersion(version);
            ApiResponse<APIProductDTO> response = restAPIPublisher.updateAPIProduct(product);
            Assert.assertEquals(response.getStatusCode(), HttpStatus.SC_OK, "Update with version " + version);
            Assert.assertEquals(response.getData().getVersion(), NEW_VERSION, "Update with version " + version);
            assertContextAndVersionUnchanged("Update with version " + version);
        }

        // The API Product exports at its own version. The other version wasn't created as an API Product of its own.
        APIProductDTO product = restAPIPublisher.getApiProduct(updateProductId);
        Assert.assertNotNull(restAPIPublisher.exportAPIProduct(UPDATE_PRODUCT_NAME, NEW_VERSION, product.getProvider(),
                "JSON"), "Export of version " + NEW_VERSION);
        try {
            restAPIPublisher.exportAPIProduct(UPDATE_PRODUCT_NAME, "9.9.9", product.getProvider(), "JSON");
            Assert.fail("An API Product was created with version 9.9.9");
        } catch (ApiException e) {
            Assert.assertEquals(e.getCode(), HttpStatus.SC_NOT_FOUND, e.getResponseBody());
        }

        // A blank version isn't a missing one.
        product.setVersion("");
        assertUpdateRejected(product, "Update with a blank version", "400_version");
        assertContextAndVersionUnchanged("Update with a blank version");
    }

    @Test(groups = {"wso2.am"}, description = "After the updates, a new revision of the API Product is served on "
            + "its original context only", dependsOnMethods = "testAPIProductUpdateKeepsStoredVersion")
    public void testUpdatedAPIProductIsServedOnOriginalContext() throws Exception {

        apiProductTestHelper.createAndDeployAPIProductRevision(updateProductId);
        Assert.assertEquals(waitForGatewayAPIInfo(restAPIGateway, updateProductId, Objects::nonNull).getContext(),
                resolvedContext(updateContext, NEW_VERSION));
        assertInvocationStatus(productUrl(updateContext, NEW_VERSION, "/open"), noCredentials(), HttpStatus.SC_OK);
        assertInvocationStatus(productUrl(updateContext, NEW_VERSION, "/secured"), bearer(), HttpStatus.SC_OK);

        List<String> urls = new ArrayList<>();
        for (String path : new String[]{"productcontextupdated/" + NEW_VERSION, NEW_VERSION + updateContext,
                updateContext.substring(1) + "/9.9.9", updateContext.substring(1) + "/" + VERSION}) {
            urls.add(getAPIInvocationURLHttps(path) + "/open");
        }
        if (!isSuperTenant()) {
            urls.add(getAPIInvocationURLHttps(updateContext.substring(1), NEW_VERSION)
                    .replace("/t/" + user.getUserDomain(), "") + "/open");
        }
        for (String url : urls) {
            assertInvocationStatus(url, noCredentials(), HttpStatus.SC_NOT_FOUND);
        }
    }

    @Test(groups = {"wso2.am"}, description = "An API Product with a version first context is served at "
            + "/<version>/<context>, and an update keeps the context")
    public void testVersionFirstContextIsKept() throws Exception {

        APIProductDTO product = createProduct(VERSION_FIRST_PRODUCT_NAME, "/{version}" + VERSION_FIRST_CONTEXT,
                VERSION_FIRST_VERSION);
        ApiResponse<APIProductDTO> response =
                restAPIPublisher.updateAPIProduct(restAPIPublisher.getApiProduct(product.getId()));
        Assert.assertEquals(response.getStatusCode(), HttpStatus.SC_OK);
        Assert.assertEquals(response.getData().getContext(), product.getContext(), "Context after an update");
        Assert.assertEquals(restAPIPublisher.getApiProduct(product.getId()).getContext(), product.getContext(),
                "Stored context after an update");

        apiProductTestHelper.createAndDeployAPIProductRevision(product.getId());
        assertInvocationStatus(getAPIInvocationURLHttps(VERSION_FIRST_VERSION + VERSION_FIRST_CONTEXT) + "/open",
                noCredentials(), HttpStatus.SC_OK);
    }

    @Test(groups = {"wso2.am"}, description = "Importing an API Product over an existing one keeps its context: a "
            + "changed, version first or unprefixed context in the archive is ignored")
    public void testImportOverwriteKeepsContext() throws Exception {

        importProduct = createProduct(IMPORT_PRODUCT_NAME, IMPORT_CONTEXT, VERSION);
        importArchive = restAPIPublisher.exportAPIProduct(IMPORT_PRODUCT_NAME, VERSION,
                importProduct.getProvider(), "JSON");

        // The last context has no tenant prefix. In the super tenant it is the same as the stored context.
        for (String context : new String[]{"/productcontextimportmoved", "/{version}" + IMPORT_CONTEXT,
                IMPORT_CONTEXT}) {
            File archive = editExportedAPIProduct(importArchive, data -> data.addProperty("context", context));
            Assert.assertEquals(restAPIPublisher.importAPIProduct(archive, true, true).getStatusCode(),
                    HttpStatus.SC_OK, "Import with context " + context);
            APIProductDTO product = restAPIPublisher.getApiProduct(importProduct.getId());
            Assert.assertEquals(product.getContext(), importProduct.getContext(), "Import with context " + context);
            Assert.assertEquals(product.getVersion(), VERSION, "Import with context " + context);
        }
    }

    @Test(groups = {"wso2.am"}, description = "Importing an API Product without a version over an existing one "
            + "updates the existing 1.0.0 version", dependsOnMethods = "testImportOverwriteKeepsContext")
    public void testImportOverwriteWithoutVersion() throws Exception {

        File archive = editExportedAPIProduct(importArchive, data -> {
            data.remove("version");
            data.addProperty("description", IMPORT_DESCRIPTION);
        });
        Assert.assertEquals(restAPIPublisher.importAPIProduct(archive, true, true).getStatusCode(),
                HttpStatus.SC_OK);

        APIProductDTO product = restAPIPublisher.getApiProduct(importProduct.getId());
        Assert.assertEquals(product.getDescription(), IMPORT_DESCRIPTION,
                "The import didn't update the existing API Product");
        Assert.assertEquals(product.getVersion(), VERSION);
        Assert.assertEquals(product.getContext(), importProduct.getContext());
        Assert.assertEquals(apiProductTestHelper.waitForAPIProducts(IMPORT_PRODUCT_NAME, 1).size(), 1,
                "The import created another API Product");
    }

    @Test(groups = {"wso2.am"}, description = "Importing a new API Product without a version creates version 1.0.0 "
            + "with a context that can be invoked", dependsOnMethods = "testImportOverwriteKeepsContext")
    public void testImportNewAPIProductWithoutVersion() throws Exception {

        File archive = editExportedAPIProduct(importArchive, data -> {
            data.addProperty("name", IMPORT_NEW_PRODUCT_NAME);
            data.addProperty("context", IMPORT_NEW_CONTEXT);
            data.remove("id");
            data.remove("version");
        });
        Assert.assertEquals(restAPIPublisher.importAPIProduct(archive, true, false).getStatusCode(),
                HttpStatus.SC_OK);

        String importedId = apiProductTestHelper.getAPIProductId(IMPORT_NEW_PRODUCT_NAME, VERSION,
                importProduct.getProvider());
        Assert.assertEquals(restAPIPublisher.getApiProduct(importedId).getVersion(), VERSION);
        apiProductTestHelper.createAndDeployAPIProductRevision(importedId);
        apiProductTestHelper.publishAPIProduct(importedId);
        Assert.assertEquals(waitForGatewayAPIInfo(restAPIGateway, importedId, Objects::nonNull).getContext(),
                resolvedContext(IMPORT_NEW_CONTEXT, VERSION));
        assertInvocationStatus(productUrl(IMPORT_NEW_CONTEXT, VERSION, "/open"), noCredentials(), HttpStatus.SC_OK);
    }

    @Test(groups = {"wso2.am"}, description = "Importing an existing API Product without overwrite is rejected "
            + "with 409", dependsOnMethods = "testImportOverwriteKeepsContext")
    public void testImportExistingAPIProductWithoutOverwriteIsRejected() throws Exception {

        try {
            restAPIPublisher.importAPIProduct(importArchive, true, false);
            Assert.fail("An existing API Product was imported without overwrite");
        } catch (ApiException e) {
            Assert.assertEquals(e.getCode(), HttpStatus.SC_CONFLICT, e.getResponseBody());
            Assert.assertEquals(getErrorCode(e.getResponseBody()), ALREADY_EXISTS, e.getResponseBody());
        }
        Assert.assertEquals(apiProductTestHelper.waitForAPIProducts(IMPORT_PRODUCT_NAME, 1).size(), 1);
    }

    @AfterClass(alwaysRun = true)
    public void destroy() {

        if (apiProductTestHelper != null) {
            cleanUpArtifacts();
        }
    }

    /**
     * Delete the artifacts created by this test class, and any left by name (for example an API Product imported by
     * a failed test), so that a run starts clean after an interrupted one.
     */
    private void cleanUpArtifacts() {

        apiProductTestHelper.deleteArtifacts(Collections.singletonList(APPLICATION_NAME),
                Arrays.asList(NO_VERSION_PRODUCT_NAME, UPDATE_PRODUCT_NAME, IMPORT_PRODUCT_NAME,
                        IMPORT_NEW_PRODUCT_NAME, BLANK_VERSION_PRODUCT_NAME, VERSION_FIRST_PRODUCT_NAME),
                Collections.singletonList(API_NAME));
    }

    /**
     * Create an API Product with both resources of the API.
     *
     * @param version Version, or null to leave it out of the request
     */
    private APIProductDTO createProduct(String name, String context, String version) throws ApiException {

        return apiProductTestHelper.createAPIProduct(DtoFactory.createApiProductDTO(user.getUserName(), name, context,
                version, Collections.singletonList(selectResources(api, "/secured", "/open")),
                Collections.singletonList(UNLIMITED)));
    }

    /**
     * Assert that creating an API Product is rejected with the given status and error code.
     *
     * @param version      Version, or null to leave it out of the request
     * @param expectedCode Error code, or for a 400 the code of the field error, for example 400_version
     */
    private void assertCreateRejected(String name, String context, String version, int expectedStatus,
                                      String expectedCode) {

        try {
            createProduct(name, context, version);
            Assert.fail("API Product " + name + " was created with context " + context + " and version " + version);
        } catch (ApiException e) {
            String message = "Unexpected response for context " + context + " and version " + version + ": "
                    + e.getResponseBody();
            Assert.assertEquals(e.getCode(), expectedStatus, message);
            Assert.assertEquals(expectedStatus == HttpStatus.SC_BAD_REQUEST
                    ? getValidationErrorCode(e.getResponseBody()) : getErrorCode(e.getResponseBody()),
                    expectedCode, message);
        }
    }

    /**
     * Assert that an update of an API Product is rejected as invalid.
     *
     * @param expectedCode Code of the field error, for example 400_version
     */
    private void assertUpdateRejected(APIProductDTO product, String message, String expectedCode) {

        try {
            restAPIPublisher.updateAPIProduct(product);
            Assert.fail(message + " was accepted");
        } catch (ApiException e) {
            Assert.assertEquals(e.getCode(), HttpStatus.SC_BAD_REQUEST, message + ": " + e.getResponseBody());
            Assert.assertEquals(getValidationErrorCode(e.getResponseBody()), expectedCode,
                    message + ": " + e.getResponseBody());
        }
    }

    private void publishAndSubscribe(String apiProductId) throws Exception {

        apiProductTestHelper.publishAPIProduct(apiProductId);
        restAPIStore.subscribeToAPI(apiProductId, applicationId, UNLIMITED);
    }

    private void assertContextAndVersionUnchanged(String message) throws Exception {

        APIProductDTO product = restAPIPublisher.getApiProduct(updateProductId);
        Assert.assertEquals(product.getContext(), updateProductContext, message + ": Publisher context");
        Assert.assertEquals(product.getVersion(), NEW_VERSION, message + ": Publisher version");
        Assert.assertEquals(restAPIStore.getAPI(updateProductId).getContext(),
                resolvedContext(updateContext, NEW_VERSION), message + ": Developer Portal context");
    }

    private boolean isSuperTenant() {

        return APIMIntegrationConstants.SUPER_TENANT_DOMAIN.equals(user.getUserDomain());
    }

    /**
     * The context the Gateway and the Developer Portal use for an API Product version.
     */
    private String resolvedContext(String context, String version) {

        return (isSuperTenant() ? "" : "/t/" + user.getUserDomain()) + context + "/" + version;
    }

    private String productUrl(String context, String version, String resource) throws Exception {

        return getAPIInvocationURLHttps(context.substring(1), version) + resource;
    }

    private Map<String, String> bearer() {

        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + accessToken);
        return headers;
    }

    private static Map<String, String> noCredentials() {

        return new HashMap<>();
    }
}
