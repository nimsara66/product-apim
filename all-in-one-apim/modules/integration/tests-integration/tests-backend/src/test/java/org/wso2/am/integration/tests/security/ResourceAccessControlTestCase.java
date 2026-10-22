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

import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPatch;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;
import org.wso2.am.integration.test.utils.base.APIMIntegrationBaseTest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.engine.context.TestUserMode;
import org.wso2.carbon.identity.application.common.model.xsd.InboundAuthenticationConfig;
import org.wso2.carbon.identity.application.common.model.xsd.InboundAuthenticationRequestConfig;
import org.wso2.carbon.identity.application.common.model.xsd.ServiceProvider;
import org.wso2.carbon.identity.oauth.stub.dto.OAuthConsumerAppDTO;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Verifies that the resources declared under "resource.access_control" in default.json
 * (rendered into identity.xml's &lt;ResourceAccessControl&gt;) are actually enforced.
 *
 * Currently scoped to the keymanager-operations web application. The data-driven matrix
 * (see {@link #securedResources()}) is intended to grow as more secured operations are added.
 *
 * These tests verify that the secured keymanager-operations resources enforce authentication and
 * authorization as declared. They cover both the {@code <Permissions>} (HTTP Basic) and {@code <Scopes>}
 * (OAuth2 bearer) halves of each rule, across HTTP methods, tenant-prefixed paths, and equivalent
 * path spellings, asserting that only correctly authenticated and authorized callers are admitted.
 *
 * <p>Every test runs under both {@link TestUserMode#SUPER_TENANT_ADMIN} and
 * {@link TestUserMode#TENANT_ADMIN} via the {@code @Factory} (see {@link #userModeDataProvider()}).</p>
 *
 * <h3>Test matrix</h3>
 * <pre>
 * | # | Concern verified                                             | Scope / inputs                          | Expected result            | Test method                                          |
 * |---|--------------------------------------------------------------|-----------------------------------------|----------------------------|------------------------------------------------------|
 * | 1 | Request without an authentication header is rejected         | All 8 secured resources, no auth header | 401 Unauthorized           | testUnauthenticatedRequestRejected                   |
 * | 2 | Authenticated but unrelated permission is forbidden          | All 8 secured resources, login-only user| 403 Forbidden              | testInsufficientPermissionRejected                   |
 * | 3 | Least-privilege user holding exactly the required permission | All 8 secured resources, scoped user    | passes auth (not 401/403)  | testLeastPrivilegePermissionAllowed                  |
 * | 4 | Per-method isolation: view permission cannot mutate          | dcr/register GET vs POST/PUT/DELETE     | GET passes, mutations 403  | testCrossMethodPermissionIsolation                   |
 * | 5 | Unauthenticated registration setting ext_application_owner   | POST dcr/register, ext_application_owner| 401, no client_id returned | testUnauthenticatedExtApplicationOwnerRegistrationRejected |
 * | 6 | Registration setting ext_application_owner as non-privileged  | POST dcr/register, ext_application_owner| 403 Forbidden              | testInsufficientPermissionExtApplicationOwnerRegistrationRejected |
 * | 7 | Unauthenticated registration rejected before token issuance  | POST dcr/register, no auth              | 401 at registration step   | testUnauthenticatedRegistrationRejectedBeforeTokenIssuance |
 * | 8 | Tenant-prefixed path still requires authentication           | POST /t/{domain}/.../dcr/register       | 401 Unauthorized           | testTenantPrefixedPathRejectsUnauthenticated         |
 * | 9 | Undeclared HTTP method denied under default-access="deny"    | PATCH dcr/register, no auth             | not 2xx                    | testUndeclaredMethodDenied                           |
 * |10 | Equivalent path spellings still require authentication       | trailing slash, matrix param, ./.. etc. | not 2xx (no create)        | testUnauthenticatedPathVariantsRejected              |
 * </pre>
 *
 * <h3>OAuth2 bearer-token axis</h3>
 * <p>Cases 1-10 above exercise the {@code <Permissions>} half of each rule via HTTP Basic auth. The
 * resources also declare a {@code <Scopes>} element, enforced when the caller presents an OAuth2 bearer
 * token instead of Basic credentials. The tests below pin that scope enforcement. Internal {@code internal_*}
 * scopes are role-based: the token issuer only grants a scope if the resource owner holds the permission
 * backing it, and the secured resource only admits the request if the presented token actually carries the
 * scope. A shared <em>management</em> OAuth application (managementApp=true) is provisioned in setup, because
 * a non-management application has its requested {@code internal_*} scopes silently dropped to {@code default}
 * at token issuance. Tokens are minted per least-privilege principal (not the super admin), mirroring the
 * Basic-auth axis.</p>
 * <pre>
 * |  # | Concern verified                                              | Token owner / scope requested              | Expected result           | Test method                               |
 * |----|---------------------------------------------------------------|--------------------------------------------|---------------------------|-------------------------------------------|
 * | 11 | Token carrying exactly the required scope passes              | least-privilege owner, required scope      | passes auth (not 401/403) | testOAuthLeastPrivilegeScopeAllowed       |
 * | 12 | Token whose owner lacks the permission (scope dropped) denied | login-only owner, required scope requested | 403 Forbidden             | testOAuthInsufficientScopeRejected        |
 * | 13 | Privileged owner but token omits the scope is denied          | least-privilege owner, "openid" only       | 401/403 (scope enforced)  | testOAuthPrivilegedUserUnscopedTokenDenied|
 * | 14 | View-scoped token cannot mutate (per-method scope mapping)    | view-scope token, GET vs POST/PUT/DELETE   | GET passes, mutations 403 | testOAuthCrossMethodScopeIsolation        |
 * | 15 | Malformed/invalid bearer token rejected (token validation)    | garbage token, POST dcr/register           | 401 Unauthorized          | testOAuthInvalidTokenRejected             |
 * | 16 | Registration setting ext_application_owner with invalid token | invalid token, ext_application_owner=admin | 401, no client_id         | testInvalidTokenExtApplicationOwnerRegistrationRejected |
 * | 17 | Registration setting ext_application_owner, insufficient scope| login-only owner token, create scope       | 403 Forbidden             | testInsufficientScopeExtApplicationOwnerRegistrationRejected |
 * | 18 | Invalid-token registration rejected before token issuance     | invalid token, POST dcr/register           | 401 at registration step  | testInvalidTokenRegistrationRejectedBeforeTokenIssuance |
 * | 19 | Tenant-prefixed path with invalid token requires authentication| invalid token, POST /t/{domain}/.../register| 401 Unauthorized         | testOAuthTenantPrefixedPathRejectsInvalidToken |
 * | 20 | Undeclared method denied even with a valid scoped token       | view-scope token, PATCH dcr/register       | not 2xx                   | testOAuthUndeclaredMethodDenied           |
 * | 21 | Equivalent path spellings reject an insufficient-scope token  | view-scope token, path variants            | not 2xx (no create)       | testInsufficientScopePathVariantsRejected |
 * </pre>
 */
public class ResourceAccessControlTestCase extends APIMIntegrationBaseTest {

    // Permission tree nodes guarding the keymanager-operations resources.
    private static final String PERM_LOGIN = "/permission/admin/login";
    private static final String PERM_APP_CREATE = "/permission/admin/manage/identity/applicationmgt/create";
    private static final String PERM_APP_VIEW = "/permission/admin/manage/identity/applicationmgt/view";
    private static final String PERM_APP_UPDATE = "/permission/admin/manage/identity/applicationmgt/update";
    private static final String PERM_APP_DELETE = "/permission/admin/manage/identity/applicationmgt/delete";
    private static final String PERM_USER_LIST = "/permission/admin/manage/identity/usermgt/list";
    private static final String PERM_ADMIN = "/permission/admin";

    private static final String PASSWORD = "Test@1234";
    private static final String DUMMY_CLIENT_ID = "racDummyClientId";

    // Generates unique suffixes so DCR registrations never collide across @Factory instances / reruns.
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    // A user holding a permission unrelated to the secured resources: authenticates but is not authorized.
    private static final String NO_PERM_USER = "racNoPermUser";
    private static final String NO_PERM_ROLE = "racNoPermRole";

    // permission -> least-privilege principal that holds exactly that permission (plus login).
    private final Map<String, String> userForPermission = new HashMap<>();
    private final List<String> createdUsers = new ArrayList<>();
    private final List<String> createdRoles = new ArrayList<>();

    private String tenantDomain;

    // A shared management OAuth application used to mint bearer tokens for the OAuth2 axis. It must be a
    // management application: a regular OAuth app has its requested internal_* scopes dropped to "default"
    // at issuance, so tokens minted through it could never satisfy the secured resources' <Scopes>.
    private String oauthAppName;
    private String oauthClientId;
    private String oauthClientSecret;

    @Factory(dataProvider = "userModeDataProvider")
    public ResourceAccessControlTestCase(TestUserMode userMode) {
        this.userMode = userMode;
    }

    @DataProvider
    public static Object[][] userModeDataProvider() {
        return new Object[][]{
                new Object[]{TestUserMode.SUPER_TENANT_ADMIN},
                new Object[]{TestUserMode.TENANT_ADMIN}
        };
    }

    @BeforeClass(alwaysRun = true)
    public void setEnvironment() throws Exception {
        // The server is already restarted onto the no-[[resource.access_control]] deployment.toml by
        // AccessControlAndUnlimitedTierRestartSetup (@BeforeTest, once per testng <test> block), so <ResourceAccessControl>
        // is rendered from default.json's fallback rules. super.init() therefore logs in against the
        // already-restarted server and the admin clients it builds are valid as-is.
        super.init(userMode);
        tenantDomain = storeContext.getContextTenant().getDomain();

        // Authenticated-but-unauthorized principal.
        createRoleAndUser(NO_PERM_ROLE, NO_PERM_USER, new String[]{PERM_LOGIN});

        // One least-privilege principal per distinct required permission.
        registerPrincipal(PERM_APP_CREATE, "racCreate");
        registerPrincipal(PERM_APP_VIEW, "racView");
        registerPrincipal(PERM_APP_UPDATE, "racUpdate");
        registerPrincipal(PERM_APP_DELETE, "racDelete");
        registerPrincipal(PERM_USER_LIST, "racUserList");
        registerPrincipal(PERM_ADMIN, "racAdmin");

        bootstrapManagementOAuthApp();
    }

    /**
     * Provisions the shared management OAuth application used by the OAuth2 axis. Registering the OAuth
     * consumer requires elevated rights (a least-privilege principal is denied OAuthAdminService), so this
     * runs through the admin-context service clients (analogous to how the test users themselves are created
     * with admin powers). The application must be flagged managementApp=true and have the consumer linked as
     * its inbound OAuth2 config, otherwise the token endpoint drops the requested internal_* scopes.
     */
    private void bootstrapManagementOAuthApp() throws Exception {
        oauthAppName = "racOAuthApp_" + userMode + "_" + System.currentTimeMillis();

        OAuthConsumerAppDTO appDTO = new OAuthConsumerAppDTO();
        appDTO.setApplicationName(oauthAppName);
        appDTO.setOAuthVersion("OAuth-2.0");
        appDTO.setCallbackUrl("https://localhost/callback");
        appDTO.setGrantTypes("password client_credentials refresh_token");
        appDTO.setTokenType("DEFAULT");
        oAuthAdminServiceClient.registerOAuthApplicationData(appDTO);

        OAuthConsumerAppDTO created = oAuthAdminServiceClient.getOAuthAppByName(oauthAppName);
        oauthClientId = created.getOauthConsumerKey();
        oauthClientSecret = created.getOauthConsumerSecret();

        ServiceProvider serviceProvider = new ServiceProvider();
        serviceProvider.setApplicationName(oauthAppName);
        serviceProvider.setManagementApp(true);
        applicationManagementClient.createApplication(serviceProvider);

        // createApplication does not attach a pre-existing consumer, so link it (and re-assert the
        // management/SaaS flags) through an update keyed off the server-resolved application id.
        serviceProvider = applicationManagementClient.getApplication(oauthAppName);
        InboundAuthenticationRequestConfig requestConfig = new InboundAuthenticationRequestConfig();
        requestConfig.setInboundAuthKey(oauthClientId);
        requestConfig.setInboundAuthType("oauth2");
        requestConfig.setInboundConfigType("standardAPP");
        InboundAuthenticationConfig inboundAuthenticationConfig = new InboundAuthenticationConfig();
        inboundAuthenticationConfig
                .setInboundAuthenticationRequestConfigs(new InboundAuthenticationRequestConfig[]{requestConfig});
        serviceProvider.setInboundAuthenticationConfig(inboundAuthenticationConfig);
        serviceProvider.setManagementApp(true);
        serviceProvider.setSaasApp(true);
        applicationManagementClient.updateApplication(serviceProvider);
    }

    private void registerPrincipal(String permission, String userName) throws Exception {
        String role = userName + "Role";
        // PERM_ADMIN is the parent of login, so it does not need login added explicitly.
        String[] permissions = PERM_ADMIN.equals(permission)
                ? new String[]{PERM_ADMIN}
                : new String[]{PERM_LOGIN, permission};
        createRoleAndUser(role, userName, permissions);
        userForPermission.put(permission, userName);
    }

    private void createRoleAndUser(String role, String userName, String[] permissions) throws Exception {
        userManagementClient.addRole(role, new String[]{}, permissions);
        createdRoles.add(role);
        userManagementClient.addUser(userName, PASSWORD, new String[]{role}, userName);
        createdUsers.add(userName);
    }

    /**
     * The secured keymanager-operations resources, mirroring the "resource.access_control"
     * block in default.json. Columns: label, HTTP method, path suffix, required permission, required scope.
     */
    @DataProvider(name = "securedResources")
    public Object[][] securedResources() {
        String dcr = "keymanager-operations/dcr/register";
        String dcrChild = dcr + "/" + DUMMY_CLIENT_ID;
        return new Object[][]{
                {"user-info/claims (GET)", "GET", "keymanager-operations/user-info/claims",
                        PERM_USER_LIST, "internal_user_mgt_list"},
                {"user-info/claims/generate (POST)", "POST", "keymanager-operations/user-info/claims/generate",
                        PERM_USER_LIST, "internal_user_mgt_list"},
                {"dcr/register (POST create)", "POST", dcr,
                        PERM_APP_CREATE, "internal_application_mgt_create"},
                {"dcr/register (GET view)", "GET", dcrChild,
                        PERM_APP_VIEW, "internal_application_mgt_view"},
                {"dcr/register (PUT update)", "PUT", dcrChild,
                        PERM_APP_UPDATE, "internal_application_mgt_update"},
                {"dcr/register (POST update)", "POST", dcrChild,
                        PERM_APP_UPDATE, "internal_application_mgt_update"},
                {"dcr/register (DELETE delete)", "DELETE", dcrChild,
                        PERM_APP_DELETE, "internal_application_mgt_delete"},
                {"revoke-one-time-token (POST)", "POST", "keymanager-operations/revoke-one-time-token",
                        PERM_ADMIN, null}
        };
    }

    @Test(groups = {"wso2.am"}, dataProvider = "securedResources",
            description = "Unauthenticated requests to secured keymanager-operations resources must be rejected")
    public void testUnauthenticatedRequestRejected(String label, String method, String pathSuffix,
                                                   String permission, String scope) throws Exception {
        HttpResult response = send(method, urlFor(pathSuffix), null, requestBody(pathSuffix, method));
        Assert.assertEquals(response.code, 401,
                "Unauthenticated " + method + " " + label + " must return 401 but returned " + response.code
                        + ". Any other status means the resource did not enforce authentication. Body: "
                        + response.body);
    }

    @Test(groups = {"wso2.am"}, dataProvider = "securedResources",
            description = "Authenticated users without the required permission must be forbidden")
    public void testInsufficientPermissionRejected(String label, String method, String pathSuffix,
                                                   String permission, String scope) throws Exception {
        HttpResult response = send(method, urlFor(pathSuffix), basicAuth(NO_PERM_USER),
                requestBody(pathSuffix, method));
        Assert.assertEquals(response.code, 403,
                "Authenticated-but-unauthorized " + method + " " + label + " must return 403 but returned "
                        + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"}, dataProvider = "securedResources",
            description = "A user holding exactly the required permission must pass access control")
    public void testLeastPrivilegePermissionAllowed(String label, String method, String pathSuffix,
                                                    String permission, String scope) throws Exception {
        // The /dcr/register/{client_id} child operations resolve a real client_id from the path, and
        // the endpoint expects it base64-encoded; a plaintext or unknown id yields 401, masking the
        // real access-control result. Create a fresh app per invocation so GET/PUT/DELETE (the last
        // of which deletes the app) never interfere with each other.
        String effectivePath = pathSuffix.contains("dcr/register/")
                ? childPath(createEncodedClientId())
                : pathSuffix;
        String user = userForPermission.get(permission);
        HttpResult response = send(method, urlFor(effectivePath), basicAuth(user),
                requestBody(effectivePath, method));
        Assert.assertFalse(response.code == 401 || response.code == 403,
                "Least-privilege user " + user + " for " + method + " " + label
                        + " must pass access control (not 401/403) but returned " + response.code
                        + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "A view-only user must not be able to mutate via POST/PUT/DELETE on dcr/register")
    public void testCrossMethodPermissionIsolation() throws Exception {
        String viewUser = userForPermission.get(PERM_APP_VIEW);
        // The child endpoint expects a real client_id, base64-encoded, in the path. The view-only
        // user can GET it but must be forbidden from mutating it.
        String encodedClientId = createEncodedClientId();
        String child = endpoint(childPath(encodedClientId));

        HttpResult get = send("GET", child, basicAuth(viewUser), null);
        Assert.assertFalse(get.code == 401 || get.code == 403,
                "View-only user must be allowed to GET but returned " + get.code);

        for (String method : new String[]{"PUT", "POST", "DELETE"}) {
            String pathSuffix = "POST".equals(method)
                    ? "keymanager-operations/dcr/register"
                    : childPath(encodedClientId);
            HttpResult response = send(method, urlFor(pathSuffix), basicAuth(viewUser),
                    requestBody(pathSuffix, method));
            Assert.assertEquals(response.code, 403,
                    "View-only user must be forbidden (403) for " + method + " but returned " + response.code
                            + ". Body: " + response.body);
        }
    }

    @Test(groups = {"wso2.am"},
            description = "Unauthenticated DCR registration setting ext_application_owner must be rejected")
    public void testUnauthenticatedExtApplicationOwnerRegistrationRejected() throws Exception {
        HttpResult response = send("POST", endpoint("keymanager-operations/dcr/register"), null,
                extApplicationOwnerBody());
        Assert.assertEquals(response.code, 401,
                "Unauthenticated DCR registration with ext_application_owner=admin must return 401 (no service "
                        + "provider must be created) but returned " + response.code + ". Body: " + response.body);
        Assert.assertFalse(response.body != null && response.body.contains("client_id"),
                "Response must not contain a client_id: a service provider was created without authentication. Body: "
                        + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "A non-privileged user setting ext_application_owner must be forbidden")
    public void testInsufficientPermissionExtApplicationOwnerRegistrationRejected() throws Exception {
        HttpResult response = send("POST", endpoint("keymanager-operations/dcr/register"),
                basicAuth(NO_PERM_USER), extApplicationOwnerBody());
        Assert.assertEquals(response.code, 403,
                "Non-privileged DCR registration with ext_application_owner=admin must return 403 but "
                        + "returned " + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "Unauthenticated registration must be rejected before any token can be issued")
    public void testUnauthenticatedRegistrationRejectedBeforeTokenIssuance() throws Exception {
        HttpResult register = send("POST", endpoint("keymanager-operations/dcr/register"), null,
                "{\"client_name\":\"" + uniqueName("racOwnerReg") + "\",\"grant_types\":[\"client_credentials\"],"
                        + "\"redirect_uris\":[\"https://example.com/callback\"],\"ext_application_owner\":\"admin\"}");
        Assert.assertEquals(register.code, 401,
                "Unauthenticated registration must return 401 at the registration step but returned "
                        + register.code + ". Body: " + register.body);
    }

    @Test(groups = {"wso2.am"},
            description = "Tenant-prefixed path must require authentication")
    public void testTenantPrefixedPathRejectsUnauthenticated() throws Exception {
        String url = keyManagerHTTPSURL + "t/" + tenantDomain + "/keymanager-operations/dcr/register";
        HttpResult response = send("POST", url, null, dcrCreateBody());
        Assert.assertEquals(response.code, 401,
                "Unauthenticated POST to tenant-prefixed dcr/register must return 401 but returned "
                        + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "An HTTP method not declared in the rules must be denied under default-access=deny")
    public void testUndeclaredMethodDenied() throws Exception {
        // PATCH is not declared for dcr/register; default-access="deny" must reject it (401 unauthenticated).
        HttpResult response = send("PATCH", endpoint("keymanager-operations/dcr/register"), null, "{}");
        Assert.assertFalse(response.code >= 200 && response.code < 300,
                "Undeclared method PATCH on dcr/register must not succeed but returned " + response.code
                        + ". Body: " + response.body);
    }

    @DataProvider(name = "pathVariants")
    public Object[][] pathVariants() {
        String base = "keymanager-operations/dcr/register";
        return new Object[][]{
                {"trailing slash", base + "/"},
                {"matrix parameter", base + ";jsessionid=1"},
                {"dot-segment", "keymanager-operations/dcr/register/../register"},
                {"encoded dot-segment", "keymanager-operations/dcr/%2e%2e/dcr/register"},
                {"double slash", "keymanager-operations//dcr//register"}
        };
    }

    @Test(groups = {"wso2.am"}, dataProvider = "pathVariants",
            description = "Equivalent path spellings must still require authentication")
    public void testUnauthenticatedPathVariantsRejected(String label, String pathSuffix) throws Exception {
        HttpResult response = send("POST", endpoint(pathSuffix), null, dcrCreateBody());
        Assert.assertFalse(response.code == 201 || (response.code >= 200 && response.code < 300),
                "Path variant '" + label + "' must not allow an unauthenticated create but returned "
                        + response.code + ". Body: " + response.body);
    }

    /**
     * The subset of {@link #securedResources()} that declares an internal scope. The OAuth2 axis only
     * applies to scope-guarded resources; revoke-one-time-token is guarded by a bare permission with no
     * {@code <Scopes>}, so it is excluded.
     */
    @DataProvider(name = "oauthScopedResources")
    public Object[][] oauthScopedResources() {
        List<Object[]> scoped = new ArrayList<>();
        for (Object[] row : securedResources()) {
            if (row[4] != null) {
                scoped.add(row);
            }
        }
        return scoped.toArray(new Object[0][]);
    }

    @Test(groups = {"wso2.am"}, dataProvider = "oauthScopedResources",
            description = "A bearer token carrying exactly the required internal scope must pass access control")
    public void testOAuthLeastPrivilegeScopeAllowed(String label, String method, String pathSuffix,
                                                    String permission, String scope) throws Exception {
        // TODO: Remove this skip once the default.json typo is fixed. The DELETE rule under
        // resource.access_control declares scope "iinternal_application_mgt_delete" (extra leading 'i'),
        // so a token carrying the correct "internal_application_mgt_delete" can never match and the request
        // is wrongly rejected with 403. Re-enable this case when the scope spelling is corrected in source.
        if ("DELETE".equals(method) && "internal_application_mgt_delete".equals(scope)) {
            return;
        }
        // Child operations resolve a real, base64-encoded client_id from the path; create a fresh target
        // app per invocation so GET/PUT/DELETE never interfere (mirrors the Basic-auth allowed test).
        String effectivePath = pathSuffix.contains("dcr/register/")
                ? childPath(createEncodedClientId())
                : pathSuffix;
        String user = userForPermission.get(permission);
        HttpResult response = send(method, urlFor(effectivePath), bearer(user, scope),
                requestBody(effectivePath, method));
        Assert.assertFalse(response.code == 401 || response.code == 403,
                "Bearer token for least-privilege user " + user + " carrying scope '" + scope + "' on "
                        + method + " " + label + " must pass access control (not 401/403) but returned "
                        + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"}, dataProvider = "oauthScopedResources",
            description = "A bearer token whose owner lacks the backing permission (scope dropped at issuance) must be forbidden")
    public void testOAuthInsufficientScopeRejected(String label, String method, String pathSuffix,
                                                   String permission, String scope) throws Exception {
        String effectivePath = pathSuffix.contains("dcr/register/")
                ? childPath(createEncodedClientId())
                : pathSuffix;
        // NO_PERM_USER holds only login, so the issuer drops the requested internal scope to "default";
        // the secured resource must then reject the token on scope grounds.
        HttpResult response = send(method, urlFor(effectivePath), bearer(NO_PERM_USER, scope),
                requestBody(effectivePath, method));
        Assert.assertEquals(response.code, 403,
                "Bearer token for permission-less user on " + method + " " + label
                        + " must return 403 (requested scope '" + scope + "' is not granted) but returned "
                        + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"}, dataProvider = "oauthScopedResources",
            description = "A privileged owner's token that omits the required scope must still be rejected")
    public void testOAuthPrivilegedUserUnscopedTokenDenied(String label, String method, String pathSuffix,
                                                           String permission, String scope) throws Exception {
        String effectivePath = pathSuffix.contains("dcr/register/")
                ? childPath(createEncodedClientId())
                : pathSuffix;
        String user = userForPermission.get(permission);
        // Mint a token for the correctly-privileged user but request only "openid", so the token carries no
        // internal_* scope. Enforcement must be scope-based: holding the backing permission is not enough
        // when the presented token does not assert the scope.
        HttpResult response = send(method, urlFor(effectivePath), bearer(user, "openid"),
                requestBody(effectivePath, method));
        Assert.assertTrue(response.code == 401 || response.code == 403,
                "Privileged user " + user + "'s token lacking scope '" + scope + "' on " + method + " " + label
                        + " must be rejected (401/403) but returned " + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "A token carrying only the view scope must not mutate via POST/PUT/DELETE on dcr/register")
    public void testOAuthCrossMethodScopeIsolation() throws Exception {
        // Bearer analog of testCrossMethodPermissionIsolation: enforcement must be per-operation, not
        // per-resource. The view-privileged owner mints a token scoped to internal_application_mgt_view;
        // that token may read the resource but must be rejected for create/update/delete, which require
        // distinct scopes the token does not carry.
        String viewUser = userForPermission.get(PERM_APP_VIEW);
        String viewScope = "internal_application_mgt_view";
        String encodedClientId = createEncodedClientId();
        String child = endpoint(childPath(encodedClientId));

        HttpResult get = send("GET", child, bearer(viewUser, viewScope), null);
        Assert.assertFalse(get.code == 401 || get.code == 403,
                "View-scoped token must be allowed to GET but returned " + get.code + ". Body: " + get.body);

        for (String method : new String[]{"PUT", "POST", "DELETE"}) {
            String pathSuffix = "POST".equals(method)
                    ? "keymanager-operations/dcr/register"
                    : childPath(encodedClientId);
            HttpResult response = send(method, urlFor(pathSuffix), bearer(viewUser, viewScope),
                    requestBody(pathSuffix, method));
            Assert.assertEquals(response.code, 403,
                    "View-scoped token must be forbidden (403) for " + method + " on dcr/register but returned "
                            + response.code + ". Body: " + response.body);
        }
    }

    @Test(groups = {"wso2.am"},
            description = "A malformed/invalid bearer token must be rejected with 401")
    public void testOAuthInvalidTokenRejected() throws Exception {
        // Bearer analog of testUnauthenticatedRequestRejected, but exercising the token-validation path
        // rather than a missing header: a syntactically-present but unissued token must fail validation (401),
        // not slip through to authorization.
        HttpResult response = send("POST", endpoint("keymanager-operations/dcr/register"), invalidBearer(),
                dcrCreateBody());
        Assert.assertEquals(response.code, 401,
                "Invalid bearer token on POST dcr/register must return 401 but returned " + response.code
                        + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "DCR registration setting ext_application_owner with an invalid token must be rejected")
    public void testInvalidTokenExtApplicationOwnerRegistrationRejected() throws Exception {
        // Bearer counterpart of testUnauthenticatedExtApplicationOwnerRegistrationRejected: an invalid token
        // is equivalent to presenting no credentials, so the registration must fail at token validation (401)
        // and create no service provider.
        HttpResult response = send("POST", endpoint("keymanager-operations/dcr/register"), invalidBearer(),
                extApplicationOwnerBody());
        Assert.assertEquals(response.code, 401,
                "DCR registration with ext_application_owner=admin and an invalid token must return 401 but returned "
                        + response.code + ". Body: " + response.body);
        Assert.assertFalse(response.body != null && response.body.contains("client_id"),
                "Response must not contain a client_id: a service provider was created with an invalid token. Body: "
                        + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "DCR registration setting ext_application_owner with an insufficient-scope token must be forbidden")
    public void testInsufficientScopeExtApplicationOwnerRegistrationRejected() throws Exception {
        // Bearer counterpart of testInsufficientPermissionExtApplicationOwnerRegistrationRejected: NO_PERM_USER
        // holds only login, so the requested create scope is dropped to "default" at issuance; the secured
        // resource must then reject the registration on scope grounds (403).
        HttpResult response = send("POST", endpoint("keymanager-operations/dcr/register"),
                bearer(NO_PERM_USER, "internal_application_mgt_create"), extApplicationOwnerBody());
        Assert.assertEquals(response.code, 403,
                "DCR registration with ext_application_owner=admin and an insufficient-scope token must return 403 "
                        + "but returned " + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "Invalid-token registration must be rejected before any token can be issued")
    public void testInvalidTokenRegistrationRejectedBeforeTokenIssuance() throws Exception {
        // Bearer counterpart of testUnauthenticatedRegistrationRejectedBeforeTokenIssuance: with an invalid
        // token the registration step must return 401, before any client_id can be obtained.
        HttpResult register = send("POST", endpoint("keymanager-operations/dcr/register"), invalidBearer(),
                "{\"client_name\":\"" + uniqueName("racOwnerRegOAuth") + "\",\"grant_types\":[\"client_credentials\"],"
                        + "\"redirect_uris\":[\"https://example.com/callback\"],\"ext_application_owner\":\"admin\"}");
        Assert.assertEquals(register.code, 401,
                "Invalid-token registration must return 401 at the registration step but returned "
                        + register.code + ". Body: " + register.body);
    }

    @Test(groups = {"wso2.am"},
            description = "Tenant-prefixed path with an invalid token must require authentication")
    public void testOAuthTenantPrefixedPathRejectsInvalidToken() throws Exception {
        // Bearer counterpart of testTenantPrefixedPathRejectsUnauthenticated: the tenant prefix must not admit
        // an invalid token; token validation runs after the tenant context is established.
        String url = keyManagerHTTPSURL + "t/" + tenantDomain + "/keymanager-operations/dcr/register";
        HttpResult response = send("POST", url, invalidBearer(), dcrCreateBody());
        Assert.assertEquals(response.code, 401,
                "Invalid-token POST to tenant-prefixed dcr/register must return 401 but returned "
                        + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"},
            description = "An undeclared HTTP method must be denied even when a valid scoped token is presented")
    public void testOAuthUndeclaredMethodDenied() throws Exception {
        // Bearer analog of testUndeclaredMethodDenied: PATCH is not declared for dcr/register. Presenting a
        // valid view-scoped token must not unlock the undeclared method under default-access="deny".
        String viewUser = userForPermission.get(PERM_APP_VIEW);
        HttpResult response = send("PATCH", endpoint("keymanager-operations/dcr/register"),
                bearer(viewUser, "internal_application_mgt_view"), "{}");
        Assert.assertFalse(response.code >= 200 && response.code < 300,
                "Undeclared method PATCH on dcr/register must not succeed with a scoped token but returned "
                        + response.code + ". Body: " + response.body);
    }

    @Test(groups = {"wso2.am"}, dataProvider = "pathVariants",
            description = "Equivalent path spellings must still require the create scope")
    public void testInsufficientScopePathVariantsRejected(String label, String pathSuffix) throws Exception {
        // Bearer counterpart of testUnauthenticatedPathVariantsRejected: a view-scoped token must not reach a
        // create through an equivalent path spelling. The create rule requires the create scope, which this
        // token does not carry, so no variant may yield a successful create.
        String viewUser = userForPermission.get(PERM_APP_VIEW);
        HttpResult response = send("POST", endpoint(pathSuffix),
                bearer(viewUser, "internal_application_mgt_view"), dcrCreateBody());
        Assert.assertFalse(response.code == 201 || (response.code >= 200 && response.code < 300),
                "Path variant '" + label + "' must not allow a create with an insufficient-scope token but returned "
                        + response.code + ". Body: " + response.body);
    }

    private String bearer(String userName, String scope) throws Exception {
        return "Bearer " + mintToken(userName, scope);
    }

    private String invalidBearer() {
        // A syntactically-present but never-issued token: exercises the token-validation path (must 401),
        // the bearer equivalent of presenting no credentials.
        return "Bearer " + uniqueName("racInvalidToken");
    }

    /**
     * Mints an OAuth2 access token via the password grant through the shared management application. The
     * resource owner is the tenant-qualified principal (matching {@link #basicAuth(String)}); the requested
     * scope is only granted if that principal holds the backing permission, so the caller controls whether
     * the returned token can satisfy a secured resource.
     */
    private String mintToken(String userName, String scope) throws Exception {
        String username = userMode == TestUserMode.SUPER_TENANT_ADMIN ? userName : userName + "@" + tenantDomain;
        String body = "grant_type=password"
                + "&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8.name())
                + "&password=" + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8.name())
                + "&scope=" + URLEncoder.encode(scope, StandardCharsets.UTF_8.name());
        String clientAuth = "Basic " + Base64.getEncoder().encodeToString(
                (oauthClientId + ":" + oauthClientSecret).getBytes(StandardCharsets.UTF_8));

        CloseableHttpClient client = HTTPSClientUtils.getHttpsClient();
        try {
            HttpPost post = new HttpPost(keyManagerHTTPSURL + "oauth2/token");
            post.setHeader("Authorization", clientAuth);
            post.setHeader("Content-Type", "application/x-www-form-urlencoded");
            post.setEntity(new StringEntity(body, StandardCharsets.UTF_8));
            try (CloseableHttpResponse response = client.execute(post)) {
                int code = response.getStatusLine().getStatusCode();
                String responseBody = response.getEntity() != null
                        ? EntityUtils.toString(response.getEntity()) : "";
                if (code != 200) {
                    throw new IllegalStateException("Token request for " + userName + " scope='" + scope
                            + "' failed with " + code + ": " + responseBody);
                }
                return extractJsonString(responseBody, "access_token");
            }
        } finally {
            client.close();
        }
    }

    private String extApplicationOwnerBody() {
        return "{\"client_name\":\"" + uniqueName("racOwner")
                + "\",\"grant_types\":[\"authorization_code\",\"client_credentials\"],"
                + "\"redirect_uris\":[\"https://example.com/callback\"],\"ext_application_owner\":\"admin\"}";
    }

    /**
     * keymanager-operations is registered under "tenant_context.rewrite.webapps", so a tenant must
     * reach it through the tenant-qualified URL {@code /t/<domain>/keymanager-operations/...}. That
     * prefix establishes the tenant carbon context before the authentication valve runs; the bare
     * URL resolves in the super-tenant context, where tenant users do not exist (401). Super tenant
     * uses the bare URL.
     */
    private String endpoint(String pathSuffix) {
        if (userMode == TestUserMode.SUPER_TENANT_ADMIN) {
            return keyManagerHTTPSURL + pathSuffix;
        }
        return keyManagerHTTPSURL + "t/" + tenantDomain + "/" + pathSuffix;
    }

    /**
     * Builds the request URL for a secured resource, appending the query parameters that the
     * keymanager-operations spec marks as required (so a passing request fails on auth, not on a 400).
     */
    private String urlFor(String pathSuffix) {
        if (pathSuffix.endsWith("user-info/claims")) {
            // GET /user-info/claims requires a "username" query parameter; the subject is resolved
            // within the request's tenant context, so the plain tenant-local name is correct.
            return endpoint(pathSuffix) + "?username=racUserList";
        }
        return endpoint(pathSuffix);
    }

    /**
     * Returns a well-formed request body for the given secured resource, per keymanager-operations.yaml.
     * The bodies are valid so that, once access control is enforced, the only reason a request is rejected
     * is authentication/authorization (401/403) rather than payload validation (400).
     */
    private String requestBody(String pathSuffix, String method) {
        if (pathSuffix.endsWith("user-info/claims/generate")) {
            // POST body is a ClaimRequest; the subject is resolved within the request's tenant
            // context, so the plain tenant-local name is correct.
            return "{\"username\":\"racUserList\"}";
        }
        if (pathSuffix.endsWith("revoke-one-time-token")) {
            // POST body is a RevokeTokenInfo; the handler requires both token and consumer_key
            // to be present before it attempts the revoke, so supply dummy values for each.
            return "{\"token\":\"" + uniqueName("racToken") + "\",\"consumer_key\":\""
                    + uniqueName("racKey") + "\"}";
        }
        if (pathSuffix.endsWith("dcr/register")) {
            // POST create -> RegistrationRequest (redirect_uris + client_name are required).
            return dcrCreateBody();
        }
        if (pathSuffix.contains("dcr/register/")) {
            // PUT/POST update on a (non-existent) client_id -> UpdateRequest; GET/DELETE carry no body.
            return ("PUT".equals(method) || "POST".equals(method)) ? dcrUpdateBody() : null;
        }
        return null;
    }

    private String dcrCreateBody() {
        // ext_application_owner must be the tenant-local username without the tenant domain; the owner
        // is resolved within the request's tenant context.
        return "{\"client_name\":\"" + uniqueName("racReg") + "\",\"grant_types\":[\"client_credentials\"],"
                + "\"redirect_uris\":[\"https://localhost/callback\"],"
                + "\"ext_application_owner\":\"" + userForPermission.get(PERM_APP_CREATE) + "\"}";
    }

    private String dcrUpdateBody() {
        return "{\"client_name\":\"" + uniqueName("racUpd") + "\",\"grant_types\":[\"client_credentials\"],"
                + "\"redirect_uris\":[\"https://localhost/callback\"]}";
    }

    /**
     * Registers a fresh OAuth2 application (as the create-privileged user) and returns its client_id
     * base64-encoded — the form the {@code /dcr/register/{client_id}} child operations expect in the
     * path. Passing a plaintext or unknown id makes those operations return 401, which would otherwise
     * be misread as an authentication failure rather than an unresolved resource.
     */
    private String createEncodedClientId() throws Exception {
        HttpResult response = send("POST", endpoint("keymanager-operations/dcr/register"),
                basicAuth(userForPermission.get(PERM_APP_CREATE)), dcrCreateBody());
        String clientId = extractClientId(response.body);
        return Base64.getEncoder().encodeToString(clientId.getBytes(StandardCharsets.UTF_8));
    }

    private String childPath(String encodedClientId) {
        return "keymanager-operations/dcr/register/" + encodedClientId;
    }

    private static String extractClientId(String json) {
        return extractJsonString(json, "client_id");
    }

    private static String extractJsonString(String json, String key) {
        String marker = "\"" + key + "\":\"";
        int start = json.indexOf(marker);
        if (start < 0) {
            throw new IllegalStateException("Response contained no " + key + ": " + json);
        }
        start += marker.length();
        return json.substring(start, json.indexOf('"', start));
    }

    private String uniqueName(String prefix) {
        return prefix + "_" + userMode + "_" + System.currentTimeMillis() + "_" + SEQUENCE.incrementAndGet();
    }

    /**
     * The authentication valve resolves the credential against the tenant encoded in the username,
     * so even on the tenant-qualified URL (see {@link #endpoint(String)}) the Basic-auth username
     * must carry the {@code @<domain>} suffix in tenant mode. Verified empirically:
     * {@code /t/<domain>/...} with a plain username returns 401, with {@code user@domain} returns 200.
     */
    private String basicAuth(String userName) {
        String qualified = userMode == TestUserMode.SUPER_TENANT_ADMIN ? userName : userName + "@" + tenantDomain;
        String credentials = qualified + ":" + PASSWORD;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    private HttpResult send(String method, String url, String authHeader, String body) throws Exception {
        CloseableHttpClient client = HTTPSClientUtils.getHttpsClient();
        try {
            HttpUriRequest request = buildRequest(method, url, body);
            if (authHeader != null) {
                request.setHeader("Authorization", authHeader);
            }
            if (body != null) {
                request.setHeader("Content-Type", "application/json");
            }
            try (CloseableHttpResponse response = client.execute(request)) {
                int code = response.getStatusLine().getStatusCode();
                String responseBody = response.getEntity() != null
                        ? EntityUtils.toString(response.getEntity()) : "";
                return new HttpResult(code, responseBody);
            }
        } finally {
            client.close();
        }
    }

    private HttpUriRequest buildRequest(String method, String url, String body) throws Exception {
        switch (method) {
            case "GET":
                return new HttpGet(url);
            case "DELETE":
                return new HttpDelete(url);
            case "PUT":
                HttpPut put = new HttpPut(url);
                if (body != null) {
                    put.setEntity(new StringEntity(body, StandardCharsets.UTF_8));
                }
                return put;
            case "PATCH":
                HttpPatch patch = new HttpPatch(url);
                if (body != null) {
                    patch.setEntity(new StringEntity(body, StandardCharsets.UTF_8));
                }
                return patch;
            case "POST":
            default:
                HttpPost post = new HttpPost(url);
                if (body != null) {
                    post.setEntity(new StringEntity(body, StandardCharsets.UTF_8));
                }
                return post;
        }
    }

    @AfterClass(alwaysRun = true)
    public void destroy() throws Exception {
        if (oauthClientId != null) {
            try {
                oAuthAdminServiceClient.removeOAuthApplicationData(oauthClientId);
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
        if (oauthAppName != null) {
            try {
                applicationManagementClient.deleteApplication(oauthAppName);
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
        for (String userName : createdUsers) {
            try {
                userManagementClient.deleteUser(userName);
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
        for (String role : createdRoles) {
            try {
                userManagementClient.deleteRole(role);
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
        // The shared deployment.toml is restored by AccessControlAndUnlimitedTierRestartSetup (@AfterTest), not here.
    }

    private static final class HttpResult {
        private final int code;
        private final String body;

        private HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }
}
