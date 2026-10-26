/*
 *  Copyright (c) 2019, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 *  WSO2 Inc. licenses this file to you under the Apache License,
 *  Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */

package org.wso2.am.integration.test.impl;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.http.HttpStatus;
import org.json.JSONArray;
import org.json.JSONObject;
import org.testng.Assert;
import org.wso2.am.integration.clients.gateway.api.v2.dto.URLMappingDTO;
import org.wso2.am.integration.clients.publisher.api.ApiException;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.APIOperationsDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.WorkflowResponseDTO;
import org.wso2.am.integration.clients.publisher.api.v1.dto.*;
import org.wso2.am.integration.clients.store.api.v1.dto.APIBusinessInformationDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.APIInfoDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.APIListDTO;
import org.wso2.am.integration.clients.store.api.v1.dto.*;
import org.wso2.am.integration.test.Constants;
import org.wso2.am.integration.test.utils.APIManagerIntegrationTestException;
import org.wso2.am.integration.test.utils.bean.APILifeCycleState;
import org.wso2.am.integration.test.utils.bean.APIRequest;
import org.wso2.am.integration.test.utils.bean.APIRevisionDeployUndeployRequest;
import org.wso2.am.integration.test.utils.bean.APIRevisionRequest;
import org.wso2.am.integration.test.utils.http.HTTPSClientUtils;
import org.wso2.carbon.automation.test.utils.http.client.HttpResponse;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * A collection of helper methods to aid in setting up and testing APIProducts
 */
public class ApiProductTestHelper {

    public static final String AUTH_TYPE_SECURED = "Application & Application User";
    public static final String AUTH_TYPE_NONE = "None";
    /** Gateway error code of a request with an invalid username, password or token. */
    public static final String INVALID_CREDENTIALS = "900901";
    /** Gateway error code of a request without credentials to a secured resource. */
    public static final String MISSING_CREDENTIALS = "900902";
    /** Gateway error code of a token without a scope the resource needs. */
    public static final String INVALID_SCOPE = "900910";
    private static final Pattern ERROR_CODE = Pattern.compile("\"code\"\\s*:\\s*\"?(\\d+)|<(?:\\w+:)?code>(\\d+)<");
    private static final Log log = LogFactory.getLog(ApiProductTestHelper.class);
    private static final int LIST_LIMIT = 1000;
    private static final long WAIT_TIMEOUT_MILLIS = 60000;
    private static final long POLL_INTERVAL_MILLIS = 1000;
    private static final int REVISION_ATTEMPTS = 3;

    private RestAPIPublisherImpl restAPIPublisher;
    private RestAPIStoreImpl restAPIStore;
    // The Publisher lists APIs and API Products from a search index, which takes a few seconds to have a new one, so
    // deleteArtifacts also deletes the ones created through this helper by ID.
    private final Set<String> createdApiIds = new LinkedHashSet<>();
    private final Set<String> createdApiProductIds = new LinkedHashSet<>();

    public ApiProductTestHelper(RestAPIPublisherImpl restAPIPublisher, RestAPIStoreImpl restAPIStore) {

        this.restAPIPublisher = restAPIPublisher;
        this.restAPIStore = restAPIStore;
    }

    public APIProductDTO createAPIProductInPublisher(String provider, String name, String context, String version,
            List<APIDTO> apisToBeUsed, List<String> policies)
            throws ApiException {
        // Select resources from APIs to be used by APIProduct
        List<ProductAPIDTO> resourcesForProduct = getResourcesForProduct(apisToBeUsed);

        // Generate APIProductDTO
        APIProductDTO apiProductDTO = DtoFactory.createApiProductDTO(provider, name, context, version,
                resourcesForProduct, policies);

        // Create APIProduct and validate response code
        APIProductDTO responseData = restAPIPublisher.addApiProduct(apiProductDTO);

        // Validate that APIProduct resources returned in response data are same as originally selected API resources
        List<ProductAPIDTO> responseResources = responseData.getApis();
        verifyAPIProductDto(responseResources, resourcesForProduct);

        // Validate mandatory fields returned in response data
        Assert.assertTrue(provider.equalsIgnoreCase(responseData.getProvider()));
        Assert.assertEquals(responseData.getName(), name);
        Assert.assertEquals(responseData.getVersion(), version);
        if ("carbon.super".equals(restAPIPublisher.tenantDomain)) {
            Assert.assertEquals(responseData.getContext(), context);
        } else {
            Assert.assertEquals(responseData.getContext(),
                    String.format("/t/%s%s", restAPIPublisher.tenantDomain, context));
        }

        return responseData;
    }

    public WorkflowResponseDTO changeLifecycleStateOfApiProduct(String apiProductId, String action,
                                                                String lifecycleChecklist) throws ApiException, APIManagerIntegrationTestException {

        WorkflowResponseDTO workflowResponseDTO = restAPIPublisher.changeAPIProductLifeCycleStatus(apiProductId, action,
                lifecycleChecklist);
        Assert.assertNotNull(workflowResponseDTO);
        return workflowResponseDTO;
    }

    private void verifyAPIProductDto(List<ProductAPIDTO> expectedProduct, List<ProductAPIDTO> actualProduct) {

        for (ProductAPIDTO expectedAPI : expectedProduct) {
            ProductAPIDTO actual = null;
            for (ProductAPIDTO actualAPI : actualProduct) {
                if (expectedAPI.getName().equals(actualAPI.getName())) {
                    actual = actualAPI;
                    break;
                }
            }
            Assert.assertNotNull(actual);
            Assert.assertNotNull(expectedAPI.getOperations());
            Assert.assertNotNull(actual.getOperations());
            //verifyOperations(actual.getOperations(), expectedAPI.getOperations());
        }
    }

    public void verfiyApiProductInPublisher(APIProductDTO responseData) throws ApiException {
        // Validate APIProduct in publisher listing
        APIProductListDTO apiProductsList = restAPIPublisher.getAllApiProducts();

        List<APIProductInfoDTO> apiProducts = apiProductsList.getList();

        boolean isAPIProductInListing = false;
        int productCount = 0;
        for (APIProductInfoDTO apiProduct : apiProducts) {
            if (apiProduct.getId().equals(responseData.getId())) {
                isAPIProductInListing = true;
                ++productCount;
                verifyApiProductInfoWithApiProductDto(apiProduct, responseData);
            }
        }

        Assert.assertTrue(isAPIProductInListing);
        Assert.assertEquals(productCount, 1);

        // Validate APIProduct by Id
        APIProductDTO returnedProduct = restAPIPublisher.getApiProduct(responseData.getId());
        verifyAPIProductDTOFromPublisher(returnedProduct, responseData);
    }

    private void verifyAPIProductDTOFromPublisher(APIProductDTO returnedProduct, APIProductDTO responseData) {

        Assert.assertEquals(returnedProduct.getId(), responseData.getId());
        Assert.assertEquals(returnedProduct.getName(), responseData.getName());
        Assert.assertEquals(returnedProduct.getContext(), responseData.getContext());
        Assert.assertEquals(returnedProduct.getDescription(), responseData.getDescription());
        Assert.assertEquals(returnedProduct.getProvider(), responseData.getProvider());
        Assert.assertEquals(returnedProduct.isHasThumbnail(), responseData.isHasThumbnail());
        Assert.assertEquals(returnedProduct.getState(), responseData.getState());
        Assert.assertEquals(returnedProduct.isEnableSchemaValidation(), responseData.isEnableSchemaValidation());
        Assert.assertEquals(returnedProduct.isResponseCachingEnabled(), responseData.isResponseCachingEnabled());
        Assert.assertEquals(returnedProduct.getCacheTimeout(), responseData.getCacheTimeout());
        Assert.assertEquals(returnedProduct.getVisibility(), responseData.getVisibility());
        Assert.assertEquals(returnedProduct.getVisibleRoles(), responseData.getVisibleRoles());
        Assert.assertEquals(returnedProduct.getVisibleTenants(), responseData.getVisibleTenants());
        Assert.assertEquals(returnedProduct.getAccessControl(), responseData.getAccessControl());
        Assert.assertEquals(returnedProduct.getAccessControlRoles(), responseData.getAccessControlRoles());
        Assert.assertEquals(returnedProduct.getApiType(), responseData.getApiType());
        Assert.assertEquals(returnedProduct.getTransport(), responseData.getTransport());
        Assert.assertEquals(returnedProduct.getTags(), responseData.getTags());
        Assert.assertEquals(returnedProduct.getPolicies(), responseData.getPolicies());
        Assert.assertEquals(returnedProduct.getApiThrottlingPolicy(), responseData.getApiThrottlingPolicy());
        Assert.assertEquals(returnedProduct.getAuthorizationHeader(), responseData.getAuthorizationHeader());
        Assert.assertEquals(returnedProduct.getSecurityScheme(), responseData.getSecurityScheme());
        Assert.assertEquals(returnedProduct.getSubscriptionAvailability(), responseData.getSubscriptionAvailability());
        Assert.assertEquals(returnedProduct.getSubscriptionAvailableTenants(),
                responseData.getSubscriptionAvailableTenants());
        Assert.assertEquals(returnedProduct.getAdditionalProperties(), responseData.getAdditionalProperties());
        Assert.assertEquals(returnedProduct.getMonetization(), responseData.getMonetization());
        Assert.assertEquals(returnedProduct.getBusinessInformation(), responseData.getBusinessInformation());
        Assert.assertEquals(returnedProduct.getCorsConfiguration(), responseData.getCorsConfiguration());
        Assert.assertEquals(returnedProduct.getCreatedTime(), responseData.getCreatedTime());
        Assert.assertEquals(returnedProduct.getLastUpdatedTime(), responseData.getLastUpdatedTime());
        Assert.assertEquals(returnedProduct.getScopes(), responseData.getScopes());
        verifyProductAPIDto(returnedProduct.getApis(), responseData.getApis());
    }

    private void verifyProductAPIDto(List<ProductAPIDTO> actual, List<ProductAPIDTO> expected) {

        for (ProductAPIDTO actualAPI : actual) {
            ProductAPIDTO matchedAPI = null;
            for (ProductAPIDTO expectedAPI : expected) {
                if (actualAPI.getName().equals(expectedAPI.getName())) {
                    matchedAPI = expectedAPI;
                    break;
                }
            }
            Assert.assertNotNull(matchedAPI);
            //verifyOperations(actualAPI.getOperations(),matchedAPI.getOperations());
        }

    }

    private void verifyOperations(List<APIOperationsDTO> actual, List<APIOperationsDTO> expected) {

        Assert.assertEquals(actual.size(), expected.size());
        for (APIOperationsDTO actualOperation : actual) {
            APIOperationsDTO matchedOperation = null;
            for (APIOperationsDTO expectedOperation : expected) {
                if (actualOperation.getTarget().equals(expectedOperation.getTarget()) &&
                        actualOperation.getVerb().equals(expectedOperation.getVerb())) {
                    matchedOperation = expectedOperation;
                    break;
                }
            }
            Assert.assertNotNull(matchedOperation);
            Assert.assertEquals(actualOperation.getAuthType(), matchedOperation.getAuthType());
            Assert.assertEquals(new HashSet(actualOperation.getScopes()),
                    new HashSet(matchedOperation.getScopes()));
            Assert.assertEquals(new HashSet(actualOperation.getUsedProductIds()),
                    new HashSet(matchedOperation.getUsedProductIds()));
            Assert.assertEquals(actualOperation.getThrottlingPolicy(),
                    matchedOperation.getThrottlingPolicy());
        }

    }

    public org.wso2.am.integration.clients.store.api.v1.dto.APIDTO verifyApiProductInPortal(APIProductDTO apiProductDTO)
            throws org.wso2.am.integration.clients.store.api.ApiException, InterruptedException {

        org.wso2.am.integration.clients.store.api.v1.dto.APIDTO responseData = restAPIStore.getAPI(apiProductDTO.getId());

        // Validate mandatory fields returned in response data
        verifyApiDtoWithApiProduct(responseData, apiProductDTO);

        boolean isAPIProductInListing = false;
        int productCount = 0;
        int tries = 0;
        while (productCount == 0 && tries < 5) {
            APIListDTO apiList = restAPIStore.getAllAPIs();
            List<APIInfoDTO> apiInfos = apiList.getList();
            for (APIInfoDTO apiInfo : apiInfos) {
                if (apiInfo.getId().equals(apiProductDTO.getId())) {
                    isAPIProductInListing = true;
                    ++productCount;
                    verifyApiInfoDtoWithApiProduct(apiInfo, apiProductDTO);
                    break;
                }
            }
            tries++;
            if (productCount == 0) {
                Thread.sleep(5000);
            }
        }

        Assert.assertTrue(isAPIProductInListing);
        Assert.assertEquals(productCount, 1);

        return responseData;
    }

    /**
     * Returns a collection of API resources which can be used by an APIProduct,
     * by selecting all resources from each available API provided
     *
     * @param apiDTOs API List
     * @return Collection of API resources to be included in an APIProduct
     */
    private List<ProductAPIDTO> getResourcesForProduct(List<APIDTO> apiDTOs) {

        Map<APIDTO, Set<APIOperationsDTO>> selectedApiResourceMapping = new HashMap<>();

        // Pick two operations from each API to be used to create the APIProduct.
        for (APIDTO apiDto : apiDTOs) {
            selectOperationsFromAPI(apiDto, selectedApiResourceMapping);
        }

        return convertToProductApiResources(selectedApiResourceMapping);
    }

    /**
     * Select all resources from a given API. Resources will be picked sequentially, where the
     * resources itself will be unordered.
     *
     * @param apiDto                     API
     * @param selectedApiResourceMapping Collection for storing the selected resources against the respective API
     */
    private void selectOperationsFromAPI(APIDTO apiDto, Map<APIDTO, Set<APIOperationsDTO>> selectedApiResourceMapping) {

        List<APIOperationsDTO> operations = apiDto.getOperations();

        Set<APIOperationsDTO> selectedOperations = new HashSet<>();
        selectedApiResourceMapping.put(apiDto, selectedOperations);

        selectedOperations.addAll(operations);
    }

    /**
     * Converts selected API resources to the APIProduct resource DTO format.
     *
     * @param selectedResources Selected API resources
     * @return Collection of APIProduct resources
     */
    private List<ProductAPIDTO> convertToProductApiResources(Map<APIDTO, Set<APIOperationsDTO>> selectedResources) {

        List<ProductAPIDTO> apiResources = new ArrayList<>();

        for (Map.Entry<APIDTO, Set<APIOperationsDTO>> entry : selectedResources.entrySet()) {
            APIDTO apiDto = entry.getKey();
            Set<APIOperationsDTO> operations = entry.getValue();

            apiResources.add(new ProductAPIDTO().
                    apiId(apiDto.getId()).
                    name(apiDto.getName()).
                    operations(new ArrayList<>(operations)));
        }

        return apiResources;
    }

    private void verifyApiProductInfoWithApiProductDto(APIProductInfoDTO apiProductInfoDTO, APIProductDTO apiProductDTO) {

        Assert.assertEquals(apiProductInfoDTO.getName(), apiProductDTO.getName());
        Assert.assertEquals(apiProductInfoDTO.getProvider(), apiProductDTO.getProvider());
        Assert.assertEquals(apiProductInfoDTO.getContext(), apiProductDTO.getContext());
        Assert.assertEquals(apiProductInfoDTO.getDescription(), apiProductDTO.getDescription());
        Assert.assertEquals(apiProductInfoDTO.isHasThumbnail(), apiProductDTO.isHasThumbnail());
        Assert.assertEquals(new HashSet<>(apiProductInfoDTO.getSecurityScheme()),
                new HashSet<>(apiProductDTO.getSecurityScheme()), "Security Scheme does not match");
        Assert.assertEquals(apiProductInfoDTO.getState(), apiProductDTO.getState());
    }

    private void verifyApiDtoWithApiProduct(org.wso2.am.integration.clients.store.api.v1.dto.APIDTO apiDTO, APIProductDTO apiProductDTO) {

        Assert.assertEquals(apiDTO.getId(), apiProductDTO.getId());
        Assert.assertEquals(apiDTO.getAdditionalProperties(), apiProductDTO.getAdditionalProperties());
        verifyBusinessInformation(apiDTO.getBusinessInformation(), apiProductDTO.getBusinessInformation());

        String context = apiProductDTO.getContext();
        String version =  apiProductDTO.getVersion();
        if (context.startsWith("/{version}")) {
            Assert.assertEquals(apiDTO.getContext(), context.replace("{version}", version));
        } else {
            Assert.assertEquals(apiDTO.getContext(), context.concat("/").concat(version));
        }

        Assert.assertEquals(apiDTO.getDescription(), apiProductDTO.getDescription());
        Assert.assertEquals(apiDTO.getLifeCycleStatus(), apiProductDTO.getState());
        Assert.assertEquals(apiDTO.getName(), apiProductDTO.getName());
        verifyResources(apiDTO.getOperations(), apiProductDTO.getApis());
        Assert.assertEquals(apiDTO.getProvider(), apiProductDTO.getProvider());
        verifyScopes(apiDTO.getScopes(), apiProductDTO.getScopes());
        Assert.assertEquals(new HashSet<>(apiDTO.getSecurityScheme()), new HashSet<>(apiProductDTO.getSecurityScheme()));
        Assert.assertEquals(new HashSet<>(apiDTO.getTags()), new HashSet<>(apiProductDTO.getTags()));
        verifyPolicies(apiDTO.getTiers(), apiProductDTO.getPolicies());
        Assert.assertEquals(new HashSet<>(apiDTO.getTransport()), new HashSet<>(apiProductDTO.getTransport()));
    }

    private void verifyApiInfoDtoWithApiProduct(APIInfoDTO apiInfo, APIProductDTO apiProductDTO) {

        Assert.assertEquals(apiInfo.getContext(), apiProductDTO.getContext());
        Assert.assertEquals(apiInfo.getDescription(), apiProductDTO.getDescription());
        Assert.assertEquals(apiInfo.getId(), apiProductDTO.getId());
        Assert.assertEquals(apiInfo.getLifeCycleStatus(), apiProductDTO.getState());
        Assert.assertEquals(apiInfo.getName(), apiProductDTO.getName());
        Assert.assertEquals(apiInfo.getProvider(), apiProductDTO.getProvider());
        Assert.assertEquals(new HashSet<>(apiInfo.getThrottlingPolicies()), new HashSet<>(apiProductDTO.getPolicies()));
    }

    private void verifyBusinessInformation(APIBusinessInformationDTO portalBusinessInfo,
                                           APIProductBusinessInformationDTO publisherBusinessInfo) {

        Assert.assertEquals(portalBusinessInfo.getBusinessOwner(), publisherBusinessInfo.getBusinessOwner());
        Assert.assertEquals(portalBusinessInfo.getBusinessOwnerEmail(), publisherBusinessInfo.getBusinessOwnerEmail());
        Assert.assertEquals(portalBusinessInfo.getTechnicalOwner(), publisherBusinessInfo.getTechnicalOwner());
        Assert.assertEquals(portalBusinessInfo.getTechnicalOwnerEmail(), publisherBusinessInfo.getTechnicalOwnerEmail());
    }

    private void verifyResources(List<org.wso2.am.integration.clients.store.api.v1.dto.APIOperationsDTO> storeAPIOperations,
                                 List<ProductAPIDTO> publisherAPIProductOperations) {

        storeAPIOperations.sort((o1, o2) -> {
            if (o1.getTarget().equals(o2.getTarget())) {
                return o1.getVerb().compareTo(o2.getVerb());
            } else {
                return o1.getTarget().compareTo(o2.getTarget());
            }
        });

        List<APIOperationsDTO> productOperations = new ArrayList<>();
        for (ProductAPIDTO publisherAPIProductOperation : publisherAPIProductOperations) {
            productOperations.addAll(publisherAPIProductOperation.getOperations());
        }

        productOperations.sort((o1, o2) -> {
            if (o1.getTarget().equals(o2.getTarget())) {
                return o1.getVerb().compareTo(o2.getVerb());
            } else {
                return o1.getTarget().compareTo(o2.getTarget());
            }
        });

        Assert.assertEquals(storeAPIOperations.size(), productOperations.size());

        for (int i = 0; i < storeAPIOperations.size(); ++i) {
            org.wso2.am.integration.clients.store.api.v1.dto.APIOperationsDTO apiOperationsDTO = storeAPIOperations.get(i);
            APIOperationsDTO operationsDTO = productOperations.get(i);

            Assert.assertEquals(apiOperationsDTO.getTarget(), operationsDTO.getTarget());
            Assert.assertEquals(apiOperationsDTO.getVerb(), operationsDTO.getVerb());
        }
    }

    private void verifyScopes(List<ScopeInfoDTO> scopeInfoDTOs, List<APIScopeDTO> apiScopeDTOS) {

        scopeInfoDTOs.sort(Comparator.comparing(ScopeInfoDTO::getName));
        List<ScopeDTO> scopeDTOs = apiScopeDTOS.stream().map(APIScopeDTO::getScope).collect(Collectors.toList());
        scopeDTOs.sort(Comparator.comparing(ScopeDTO::getName));

        Assert.assertEquals(scopeInfoDTOs.size(), scopeDTOs.size());

        for (int i = 0; i < scopeInfoDTOs.size(); ++i) {
            ScopeInfoDTO scopeInfoDTO = scopeInfoDTOs.get(i);
            ScopeDTO scopeDTO = scopeDTOs.get(i);

            Assert.assertEquals(scopeInfoDTO.getDescription(), scopeDTO.getDescription());
            Assert.assertEquals(scopeInfoDTO.getName(), scopeDTO.getName());
            Assert.assertEquals(new HashSet<>(scopeInfoDTO.getRoles()), new HashSet<>(scopeDTO.getBindings()));
        }

    }

    private void verifyPolicies(List<APITiersDTO> apiTiersDTOs, List<String> policies) {

        Assert.assertEquals(apiTiersDTOs.size(), policies.size());

        apiTiersDTOs.sort(Comparator.comparing(APITiersDTO::getTierName));
        policies.sort(Comparator.naturalOrder());

        for (int i = 0; i < apiTiersDTOs.size(); ++i) {
            APITiersDTO apiTiersDTO = apiTiersDTOs.get(i);
            Assert.assertEquals(apiTiersDTO.getTierName(), policies.get(i));
        }
    }

    /**
     * Create an API operation with the given security, rate limit and scopes.
     *
     * @param target           Resource path
     * @param authType         Security of the resource (AUTH_TYPE_SECURED or AUTH_TYPE_NONE)
     * @param throttlingPolicy Rate limiting policy of the resource
     * @param scopes           Scopes of the resource
     * @return API operation
     */
    public static APIOperationsDTO createOperation(String target, String authType, String throttlingPolicy,
                                                   String... scopes) {

        APIOperationsDTO operation = new APIOperationsDTO();
        operation.setTarget(target);
        operation.setVerb("GET");
        operation.setAuthType(authType);
        operation.setThrottlingPolicy(throttlingPolicy);
        operation.setScopes(new ArrayList<>(Arrays.asList(scopes)));
        return operation;
    }

    /**
     * Create an API with the given resources, to be used by API Products.
     *
     * @param name       Name of the API
     * @param context    Context of the API
     * @param backendUrl Production and sandbox endpoint of the API
     * @param provider   Provider of the API
     * @param operations Resources of the API
     * @return Created API
     */
    public APIDTO createAPI(String name, String context, String backendUrl, String provider,
                            List<APIOperationsDTO> operations)
            throws APIManagerIntegrationTestException, MalformedURLException, ApiException {

        APIRequest apiRequest = new APIRequest(name, context, new URL(backendUrl));
        apiRequest.setVersion("1.0.0");
        apiRequest.setProvider(provider);
        apiRequest.setTiersCollection(Constants.TIERS_UNLIMITED);
        apiRequest.setOperationsDTOS(operations);
        String apiId = restAPIPublisher.addAPI(apiRequest).getData();
        createdApiIds.add(apiId);
        return restAPIPublisher.getAPIByID(apiId);
    }

    /**
     * Create an API Product. It is deleted by deleteArtifacts.
     *
     * @param apiProduct API Product to create
     * @return Created API Product
     */
    public APIProductDTO createAPIProduct(APIProductDTO apiProduct) throws ApiException {

        APIProductDTO createdApiProduct = restAPIPublisher.addApiProduct(apiProduct);
        createdApiProductIds.add(createdApiProduct.getId());
        return createdApiProduct;
    }

    /**
     * Create a new version of an API Product. It is deleted by deleteArtifacts.
     *
     * @param newVersion   Version of the copy
     * @param apiProductId UUID of the API Product to copy
     * @return UUID of the copy
     */
    public String copyAPIProduct(String newVersion, String apiProductId) throws ApiException {

        String copyId = restAPIPublisher.copyAPIProduct(newVersion, apiProductId, false).getData();
        createdApiProductIds.add(copyId);
        return copyId;
    }

    /**
     * Wait until the Publisher lists at least the given number of API Products with a name. The Publisher lists API
     * Products from a search index, which takes a few seconds to have a new one, and can take more than a minute to
     * have an imported one (use getAPIProductId for those). The listed API Products are deleted by deleteArtifacts.
     *
     * @param name  Name of the API Products
     * @param count Number of API Products to wait for
     * @return API Products with the name, which are fewer than count if the wait timed out
     */
    public List<APIProductInfoDTO> waitForAPIProducts(String name, int count)
            throws ApiException, InterruptedException {

        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MILLIS;
        List<APIProductInfoDTO> apiProducts = getAPIProductsByName(Collections.singleton(name));
        while (apiProducts.size() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_INTERVAL_MILLIS);
            apiProducts = getAPIProductsByName(Collections.singleton(name));
        }
        apiProducts.forEach(apiProduct -> createdApiProductIds.add(apiProduct.getId()));
        return apiProducts;
    }

    /**
     * Get the UUID of an API Product from its name and version, for example after an import. The search index of the
     * Publisher listing can take more than a minute to have an imported API Product, so this exports it instead. The
     * API Product is deleted by deleteArtifacts.
     *
     * @param name     Name of the API Product
     * @param version  Version of the API Product
     * @param provider Provider of the API Product
     * @return UUID of the API Product
     */
    public String getAPIProductId(String name, String version, String provider) throws ApiException, IOException {

        String apiProductId = readExportedAPIProduct(restAPIPublisher.exportAPIProduct(name, version, provider,
                "JSON")).get("id").getAsString();
        createdApiProductIds.add(apiProductId);
        return apiProductId;
    }

    private List<APIProductInfoDTO> getAPIProductsByName(Collection<String> names) throws ApiException {

        return restAPIPublisher.getAllApiProducts(LIST_LIMIT).getList().stream()
                .filter(apiProduct -> names.contains(apiProduct.getName()))
                .collect(Collectors.toList());
    }

    /**
     * Select the given resources of an API to be added to an API Product.
     *
     * @param apiDto  API
     * @param targets Resource paths to select
     * @return API Product resources of the API
     */
    public static ProductAPIDTO selectResources(APIDTO apiDto, String... targets) {

        List<String> selectedTargets = Arrays.asList(targets);
        List<APIOperationsDTO> operations = apiDto.getOperations().stream()
                .filter(operation -> selectedTargets.contains(operation.getTarget()))
                .collect(Collectors.toList());
        Assert.assertEquals(operations.size(), selectedTargets.size(),
                "Resources " + selectedTargets + " not found in API " + apiDto.getName());
        return new ProductAPIDTO().apiId(apiDto.getId()).name(apiDto.getName()).operations(operations);
    }

    /**
     * Create a revision of an API Product.
     *
     * @param apiProductId UUID of the API Product
     * @return UUID of the created revision
     */
    public String createAPIProductRevision(String apiProductId) throws ApiException {

        APIRevisionRequest apiRevisionRequest = new APIRevisionRequest();
        apiRevisionRequest.setApiUUID(apiProductId);
        apiRevisionRequest.setDescription("API Product revision");
        HttpResponse response = null;
        for (int attempt = 1; response == null; attempt++) {
            try {
                response = restAPIPublisher.addAPIProductRevision(apiRevisionRequest);
                Assert.assertNotNull(response, "Unable to create a revision of API Product " + apiProductId);
            } catch (ApiException e) {
                // A revision exports the APIs of the API Product to a temporary directory named after each API. The
                // governance compliance check of an API exports it to the same directory, so the revision fails
                // with 500 if the check runs at the same time.
                if (attempt == REVISION_ATTEMPTS || getStatusCode(e) != HttpStatus.SC_INTERNAL_SERVER_ERROR) {
                    throw e;
                }
                log.warn("Unable to create a revision of API Product " + apiProductId + ". Retrying.", e);
                try {
                    Thread.sleep(POLL_INTERVAL_MILLIS);
                } catch (InterruptedException interruption) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        return new JSONObject(response.getData()).getString("id");
    }

    /**
     * Status code of a failed Publisher request. RestAPIPublisherImpl wraps some of the exceptions of the client.
     */
    private static int getStatusCode(ApiException e) {

        return e.getCode() == 0 && e.getCause() instanceof ApiException ? ((ApiException) e.getCause()).getCode()
                : e.getCode();
    }

    /**
     * Deploy a revision of an API Product to the default Gateway environment.
     * If another revision is deployed there, it is replaced.
     *
     * @param apiProductId UUID of the API Product
     * @param revisionId   UUID of the revision
     */
    public void deployAPIProductRevision(String apiProductId, String revisionId)
            throws ApiException, APIManagerIntegrationTestException {

        HttpResponse response = restAPIPublisher.deployAPIProductRevision(apiProductId, revisionId,
                getDefaultGatewayDeployment(), "APIProduct");
        Assert.assertNotNull(response, "Unable to deploy revision " + revisionId);
        Assert.assertEquals(response.getResponseCode(), 201, "Unable to deploy revision " + revisionId);
    }

    /**
     * Undeploy a revision of an API Product from the default Gateway environment.
     *
     * @param apiProductId UUID of the API Product
     * @param revisionId   UUID of the revision
     */
    public void undeployAPIProductRevision(String apiProductId, String revisionId)
            throws ApiException, APIManagerIntegrationTestException {

        HttpResponse response = restAPIPublisher.undeployAPIProductRevision(apiProductId, revisionId,
                getDefaultGatewayDeployment());
        Assert.assertNotNull(response, "Unable to undeploy revision " + revisionId);
        Assert.assertEquals(response.getResponseCode(), 201, "Unable to undeploy revision " + revisionId);
    }

    /**
     * Create a revision of an API Product and deploy it to the default Gateway environment.
     *
     * @param apiProductId UUID of the API Product
     * @return UUID of the deployed revision
     */
    public String createAndDeployAPIProductRevision(String apiProductId)
            throws ApiException, APIManagerIntegrationTestException {

        String revisionId = createAPIProductRevision(apiProductId);
        deployAPIProductRevision(apiProductId, revisionId);
        return revisionId;
    }

    /**
     * Create a revision of an API and deploy it to the default Gateway environment.
     *
     * @param apiId UUID of the API
     * @return UUID of the deployed revision
     */
    public String createAndDeployAPIRevision(String apiId) throws ApiException, APIManagerIntegrationTestException {

        String revisionId = restAPIPublisher.addAPIRevision(apiId).getId();
        HttpResponse response = restAPIPublisher.deployAPIRevision(apiId, revisionId, getDefaultGatewayDeployment(),
                "API");
        Assert.assertNotNull(response, "Unable to deploy revision " + revisionId + " of API " + apiId);
        Assert.assertEquals(response.getResponseCode(), 201, "Unable to deploy revision " + revisionId);
        return revisionId;
    }

    /**
     * Undeploy a revision of an API from the default Gateway environment.
     *
     * @param apiId      UUID of the API
     * @param revisionId UUID of the revision
     */
    public void undeployAPIRevision(String apiId, String revisionId)
            throws ApiException, APIManagerIntegrationTestException {

        HttpResponse response = restAPIPublisher.undeployAPIRevision(apiId, revisionId, getDefaultGatewayDeployment());
        Assert.assertNotNull(response, "Unable to undeploy revision " + revisionId + " of API " + apiId);
        Assert.assertEquals(response.getResponseCode(), 201, "Unable to undeploy revision " + revisionId);
    }

    /**
     * Publish an API Product.
     *
     * @param apiProductId UUID of the API Product
     */
    public void publishAPIProduct(String apiProductId) throws ApiException, APIManagerIntegrationTestException {

        Assert.assertEquals(changeLifecycleStateOfApiProduct(apiProductId, "Publish", null).getLifecycleState()
                .getState(), APILifeCycleState.PUBLISHED.getState());
    }

    private List<APIRevisionDeployUndeployRequest> getDefaultGatewayDeployment() {

        APIRevisionDeployUndeployRequest deployment = new APIRevisionDeployUndeployRequest();
        deployment.setName(Constants.GATEWAY_ENVIRONMENT);
        deployment.setVhost("localhost");
        deployment.setDisplayOnDevportal(true);
        return Collections.singletonList(deployment);
    }

    /**
     * Wait until the Gateway holds data for an API or API Product that satisfies the given condition.
     *
     * @param restAPIGateway Gateway REST API client
     * @param apiId          UUID of the API or API Product
     * @param condition      Condition on the Gateway data, which is null when the Gateway has no data for it
     * @return The last Gateway data read, which satisfies the condition unless the wait timed out
     */
    public static org.wso2.am.integration.clients.gateway.api.v2.dto.APIInfoDTO waitForGatewayAPIInfo(
            RestAPIGatewayImpl restAPIGateway, String apiId,
            Predicate<org.wso2.am.integration.clients.gateway.api.v2.dto.APIInfoDTO> condition)
            throws APIManagerIntegrationTestException, InterruptedException {

        long waitUntil = System.currentTimeMillis() + WAIT_TIMEOUT_MILLIS;
        org.wso2.am.integration.clients.gateway.api.v2.dto.APIInfoDTO apiInfo = restAPIGateway.getAPIInfo(apiId);
        while (!condition.test(apiInfo) && System.currentTimeMillis() < waitUntil) {
            Thread.sleep(POLL_INTERVAL_MILLIS);
            apiInfo = restAPIGateway.getAPIInfo(apiId);
        }
        return apiInfo;
    }

    /**
     * Get the resources the Gateway holds for an API or API Product, keyed by "VERB /path".
     *
     * @param apiInfo Gateway data of the API or API Product
     * @return Resources keyed by HTTP method and URL pattern
     */
    public static Map<String, URLMappingDTO> getURLMappings(
            org.wso2.am.integration.clients.gateway.api.v2.dto.APIInfoDTO apiInfo) {

        Assert.assertNotNull(apiInfo, "The Gateway has no data for the API Product");
        Map<String, URLMappingDTO> urlMappings = new HashMap<>();
        for (URLMappingDTO urlMapping : apiInfo.getUrlMappings()) {
            urlMappings.put(urlMapping.getHttpMethod() + " " + urlMapping.getUrlPattern(), urlMapping);
        }
        return urlMappings;
    }

    /**
     * Invoke a resource until it returns the expected status code, or until the wait times out.
     *
     * @param url            Resource URL
     * @param headers        Request headers
     * @param expectedStatus Expected HTTP status code
     * @return The last response
     */
    public static HttpResponse waitForInvocationStatus(String url, Map<String, String> headers, int expectedStatus)
            throws IOException, InterruptedException {

        long waitUntil = System.currentTimeMillis() + WAIT_TIMEOUT_MILLIS;
        HttpResponse response = HTTPSClientUtils.doGet(url, headers);
        while (response.getResponseCode() != expectedStatus && System.currentTimeMillis() < waitUntil) {
            Thread.sleep(POLL_INTERVAL_MILLIS);
            response = HTTPSClientUtils.doGet(url, headers);
        }
        return response;
    }

    /**
     * Assert that a resource returns the expected status code, waiting until it does or until the wait times out.
     *
     * @param url            Resource URL
     * @param headers        Request headers
     * @param expectedStatus Expected HTTP status code
     */
    public static void assertInvocationStatus(String url, Map<String, String> headers, int expectedStatus)
            throws IOException, InterruptedException {

        HttpResponse response = waitForInvocationStatus(url, headers, expectedStatus);
        Assert.assertEquals(response.getResponseCode(), expectedStatus,
                "Unexpected response from " + url + ": " + response.getData());
    }

    /**
     * Assert that a resource returns the expected error status and error code, waiting until it returns the status
     * or until the wait times out.
     *
     * @param url            Resource URL
     * @param headers        Request headers
     * @param expectedStatus Expected HTTP status code
     * @param expectedCode   Expected error code, for example {@link #MISSING_CREDENTIALS}
     */
    public static void assertInvocationError(String url, Map<String, String> headers, int expectedStatus,
                                             String expectedCode) throws IOException, InterruptedException {

        HttpResponse response = waitForInvocationStatus(url, headers, expectedStatus);
        Assert.assertEquals(response.getResponseCode(), expectedStatus,
                "Unexpected response from " + url + ": " + response.getData());
        Assert.assertEquals(getErrorCode(response.getData()), expectedCode,
                "Unexpected error from " + url + ": " + response.getData());
    }

    /**
     * Get the error code of an error response of the Gateway or a REST API. The Gateway responds in JSON or XML.
     *
     * @param body Response body
     * @return The error code, or null if the body has none
     */
    public static String getErrorCode(String body) {

        Matcher matcher = ERROR_CODE.matcher(body == null ? "" : body);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
    }

    /**
     * Get the code of the first error of a validation error response of a REST API, for example 400_version for an
     * invalid version.
     *
     * @param body Response body
     * @return The code, or null if the body has no errors
     */
    public static String getValidationErrorCode(String body) {

        JSONArray errors = new JSONObject(body).optJSONArray("error");
        return errors == null || errors.length() == 0 ? null : errors.getJSONObject(0).optString("code", null);
    }

    /**
     * Invoke a resource once a second until it is throttled. Start on a minute boundary, so the requests fall in
     * one rate limiting window.
     *
     * @param url         Resource URL
     * @param headers     Request headers
     * @param maxRequests Maximum number of requests to send
     * @return true if a request was throttled (HTTP 429)
     */
    public static boolean isThrottled(String url, Map<String, String> headers, int maxRequests)
            throws IOException, InterruptedException {

        for (int i = 0; i < maxRequests; i++) {
            if (HTTPSClientUtils.doGet(url, headers).getResponseCode() == 429) {
                return true;
            }
            Thread.sleep(POLL_INTERVAL_MILLIS);
        }
        return false;
    }

    /**
     * Delete the applications, API Products (every version) and APIs with the given names, and the API Products and
     * APIs created through this helper. Applications are deleted first, which removes their subscriptions, then API
     * Products, then APIs. A failure is logged and doesn't stop the rest of the clean up, so this can run after failed
     * tests and before a test class to remove the artifacts of an interrupted run.
     * <p>
     * The Publisher lists API Products from a search index, which may not have an API Product created a few seconds
     * ago, and an API can't be deleted while an API Product uses it. So while an API can't be deleted, the API
     * Products are listed and deleted again, until the wait times out.
     *
     * @param applicationNames Names of the applications to delete
     * @param apiProductNames  Names of the API Products to delete
     * @param apiNames         Names of the APIs to delete
     */
    public void deleteArtifacts(Collection<String> applicationNames, Collection<String> apiProductNames,
                                Collection<String> apiNames) {

        try {
            for (org.wso2.am.integration.clients.store.api.v1.dto.ApplicationInfoDTO application :
                    restAPIStore.getAllApps().getList()) {
                if (applicationNames.contains(application.getName())) {
                    restAPIStore.deleteApplication(application.getApplicationId());
                }
            }
        } catch (Exception e) {
            log.warn("Unable to delete the applications " + applicationNames, e);
        }

        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MILLIS;
        Map<String, Exception> failures = deleteAPIProducts(apiProductNames);
        failures.putAll(deleteAPIs(apiNames));
        while (!failures.isEmpty() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(POLL_INTERVAL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            failures = deleteAPIProducts(apiProductNames);
            failures.putAll(deleteAPIs(apiNames));
        }
        failures.forEach((artifact, e) -> log.warn("Unable to delete " + artifact, e));
    }

    /**
     * Delete the API Products with the given names and the ones created through this helper.
     *
     * @return The API Products that couldn't be deleted, with the reason
     */
    private Map<String, Exception> deleteAPIProducts(Collection<String> apiProductNames) {

        Map<String, Exception> failures = new LinkedHashMap<>();
        Set<String> apiProductIds = new LinkedHashSet<>(createdApiProductIds);
        try {
            getAPIProductsByName(apiProductNames).forEach(apiProduct -> apiProductIds.add(apiProduct.getId()));
        } catch (ApiException e) {
            failures.put("the API Products " + apiProductNames, e);
        }
        for (String apiProductId : apiProductIds) {
            try {
                restAPIPublisher.deleteApiProduct(apiProductId);
                createdApiProductIds.remove(apiProductId);
            } catch (ApiException e) {
                if (e.getCode() == HttpStatus.SC_NOT_FOUND) {
                    createdApiProductIds.remove(apiProductId);
                } else {
                    failures.put("API Product " + apiProductId, e);
                }
            }
        }
        return failures;
    }

    /**
     * Delete the APIs with the given names and the ones created through this helper.
     *
     * @return The APIs that couldn't be deleted, with the reason
     */
    private Map<String, Exception> deleteAPIs(Collection<String> apiNames) {

        Map<String, Exception> failures = new LinkedHashMap<>();
        Set<String> apiIds = new LinkedHashSet<>(createdApiIds);
        try {
            for (org.wso2.am.integration.clients.publisher.api.v1.dto.APIInfoDTO api :
                    restAPIPublisher.getAllAPIs(LIST_LIMIT).getList()) {
                if (apiNames.contains(api.getName())) {
                    apiIds.add(api.getId());
                }
            }
        } catch (ApiException e) {
            failures.put("the APIs " + apiNames, e);
        }
        for (String apiId : apiIds) {
            try {
                restAPIPublisher.deleteAPI(apiId);
                createdApiIds.remove(apiId);
            } catch (ApiException e) {
                if (e.getCode() == HttpStatus.SC_NOT_FOUND) {
                    createdApiIds.remove(apiId);
                } else {
                    failures.put("API " + apiId, e);
                }
            }
        }
        return failures;
    }

    /**
     * Delete the advanced (API level) rate limiting policies with the given names, if they exist. A failure is logged
     * and doesn't stop the rest of the clean up. Delete the APIs and API Products that use the policies first.
     *
     * @param restAPIAdmin Admin REST API client
     * @param policyNames  Names of the policies to delete
     */
    public static void deleteAdvancedThrottlingPolicies(RestAPIAdminImpl restAPIAdmin,
                                                        Collection<String> policyNames) {

        try {
            for (org.wso2.am.integration.clients.admin.api.dto.ThrottlePolicyDetailsDTO policy :
                    restAPIAdmin.getThrottlePolicies("type:all").getList()) {
                if (policyNames.contains(policy.getPolicyName())) {
                    deleteQuietly(() -> restAPIAdmin.deleteAdvancedThrottlingPolicy(policy.getUuid()),
                            "rate limiting policy " + policy.getPolicyName());
                }
            }
        } catch (Exception e) {
            log.warn("Unable to delete the rate limiting policies " + policyNames, e);
        }
    }

    private interface Deletion {

        void delete() throws Exception;
    }

    private static void deleteQuietly(Deletion deletion, String artifact) {

        try {
            deletion.delete();
        } catch (Exception e) {
            log.warn("Unable to delete " + artifact, e);
        }
    }

    /**
     * Copy an exported API Product archive, changing the "data" object of its api_product.json. The archive must be
     * exported in JSON format.
     *
     * @param archive Exported API Product archive
     * @param edit    Change to apply to the "data" object
     * @return Edited copy of the archive
     */
    public static File editExportedAPIProduct(File archive, Consumer<JsonObject> edit) throws IOException {

        Path directory = Files.createTempDirectory("api-product");
        File editedArchive = Files.createTempFile("api-product", ".zip").toFile();
        editedArchive.deleteOnExit();
        try {
            extractArchive(archive, directory.toFile());
            File productFile = findAPIProductFile(directory.toFile());
            JsonObject content = readJson(productFile);
            edit.accept(content.getAsJsonObject("data"));
            Files.write(productFile.toPath(), new Gson().toJson(content).getBytes(StandardCharsets.UTF_8));
            createArchive(directory.toFile(), editedArchive);
        } finally {
            FileUtils.deleteQuietly(directory.toFile());
        }
        return editedArchive;
    }

    /**
     * Read the "data" object of the api_product.json of an exported API Product archive. The archive must be exported
     * in JSON format.
     *
     * @param archive Exported API Product archive
     * @return The "data" object
     */
    public static JsonObject readExportedAPIProduct(File archive) throws IOException {

        Path directory = Files.createTempDirectory("api-product");
        try {
            extractArchive(archive, directory.toFile());
            return readJson(findAPIProductFile(directory.toFile())).getAsJsonObject("data");
        } finally {
            FileUtils.deleteQuietly(directory.toFile());
        }
    }

    private static File findAPIProductFile(File directory) {

        List<File> productFiles = FileUtils.listFiles(directory, null, true).stream()
                .filter(file -> "api_product.json".equals(file.getName()))
                .collect(Collectors.toList());
        Assert.assertEquals(productFiles.size(), 1, "api_product.json not found in the exported archive");
        return productFiles.get(0);
    }

    private static JsonObject readJson(File file) throws IOException {

        return new JsonParser().parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    private static void extractArchive(File archive, File directory) throws IOException {

        try (ZipInputStream zipInputStream = new ZipInputStream(new FileInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zipInputStream.getNextEntry()) != null) {
                File file = new File(directory, entry.getName());
                if (!file.getCanonicalPath().startsWith(directory.getCanonicalPath() + File.separator)) {
                    throw new IOException("Archive entry is outside the target directory: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    file.mkdirs();
                } else {
                    file.getParentFile().mkdirs();
                    try (OutputStream outputStream = new FileOutputStream(file)) {
                        IOUtils.copy(zipInputStream, outputStream);
                    }
                }
            }
        }
    }

    private static void createArchive(File directory, File archive) throws IOException {

        Path root = directory.toPath();
        try (ZipOutputStream zipOutputStream = new ZipOutputStream(new FileOutputStream(archive))) {
            for (File file : FileUtils.listFiles(directory, null, true)) {
                zipOutputStream.putNextEntry(new ZipEntry(root.relativize(file.toPath()).toString()
                        .replace(File.separatorChar, '/')));
                try (InputStream inputStream = new FileInputStream(file)) {
                    IOUtils.copy(inputStream, zipOutputStream);
                }
                zipOutputStream.closeEntry();
            }
        }
    }

}
