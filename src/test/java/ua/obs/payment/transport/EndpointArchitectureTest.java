package ua.obs.payment.transport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import ua.obs.payment.api.v1.PaymentAccountOperationsServiceGrpc;
import ua.obs.payment.api.v1.PaymentBackofficeServiceGrpc;
import ua.obs.payment.api.v1.PaymentServiceGrpc;
import ua.obs.payment.api.v1.PaymentSwiftTrackingServiceGrpc;
import ua.obs.payment.web.AccountOperationController;
import ua.obs.payment.web.PaymentController;
import ua.obs.payment.web.SwiftTrackingController;

class EndpointArchitectureTest {
    private static final List<Class<?>> REST_CONTROLLERS = List.of(PaymentController.class, AccountOperationController.class,
            SwiftTrackingController.class, ua.obs.payment.web.BeneficiaryController.class, ua.obs.payment.web.PaymentBatchController.class,
            ua.obs.payment.web.StandingOrderController.class);
    private static final List<Class<?>> GRPC_ENDPOINTS = List.of(PaymentGrpcEndpoint.class,
            AccountOperationGrpcEndpoint.class, PaymentBackofficeGrpcEndpoint.class, SwiftTrackingGrpcEndpoint.class,
            StandingOrderGrpcEndpoint.class);

    @Test void controllersDeclareOnlyMappedEndpointMethodsAndKeepDtosOutside() {
        for (Class<?> controller : REST_CONTROLLERS) {
            assertThat(controller.getDeclaredClasses()).as(controller.getSimpleName() + " nested classes").isEmpty();
            for (Method method : controller.getDeclaredMethods()) {
                if (!method.isSynthetic()) {
                    assertThat(AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class))
                            .as(controller.getSimpleName() + "." + method.getName() + " must be an endpoint").isTrue();
                }
            }
        }
    }

    @Test void grpcEndpointsDeclareOnlyPublishedRpcMethods() {
        assertRpcMethods(PaymentGrpcEndpoint.class, PaymentServiceGrpc.AsyncService.class);
        assertRpcMethods(AccountOperationGrpcEndpoint.class, PaymentAccountOperationsServiceGrpc.AsyncService.class);
        assertRpcMethods(PaymentBackofficeGrpcEndpoint.class, PaymentBackofficeServiceGrpc.AsyncService.class);
        assertRpcMethods(SwiftTrackingGrpcEndpoint.class, PaymentSwiftTrackingServiceGrpc.AsyncService.class);
        assertRpcMethods(StandingOrderGrpcEndpoint.class, ua.obs.payment.api.v1.PaymentStandingOrderServiceGrpc.AsyncService.class);
    }

    @Test void transportEndpointsHaveNoPersistenceDependencies() throws Exception {
        var endpoints = new java.util.ArrayList<>(REST_CONTROLLERS);
        endpoints.addAll(GRPC_ENDPOINTS);
        for (Class<?> endpoint : endpoints) {
            String source = Files.readString(Path.of("src/main/java", endpoint.getName().replace('.', '/') + ".java"));
            assertThat(source).as(endpoint.getSimpleName() + " must access persistence through application services")
                    .doesNotContain("ua.obs.payment.persistence", "Repository", "EntityManager", "JdbcTemplate");
        }
    }

    private static void assertRpcMethods(Class<?> endpoint, Class<?> contract) {
        assertThat(endpoint.getDeclaredClasses()).as(endpoint.getSimpleName() + " nested classes").isEmpty();
        for (Method method : endpoint.getDeclaredMethods()) {
            if (!method.isSynthetic()) {
                assertThatCode(() -> contract.getMethod(method.getName(), method.getParameterTypes()))
                        .as(endpoint.getSimpleName() + "." + method.getName() + " must implement a published RPC")
                        .doesNotThrowAnyException();
            }
        }
    }
}
