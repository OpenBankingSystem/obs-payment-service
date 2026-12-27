package ua.obs.payment.domain;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PaymentTestSigningPolicyTest {
    @Test void onlyExplicitDevOrTestCanAcceptTestAuthorizationReferences() {
        for (String[] profiles:new String[][] {{},{"prod"},{"production"},{"dev","prod"},{"test","production"}}) {
            var environment=new MockEnvironment(); environment.setActiveProfiles(profiles);
            assertThatThrownBy(()->new PaymentTestSigningPolicy(true,environment)).isInstanceOf(IllegalArgumentException.class);
        }
        var environment=new MockEnvironment(); environment.setActiveProfiles("test");
        var sandbox=new PaymentTestSigningPolicy(true,environment);
        sandbox.checkReference("esign-test:01991df1-1000-7000-8000-000000000001");
        var disabled=new PaymentTestSigningPolicy(false,new MockEnvironment());
        disabled.checkReference("esign:01991df1-1000-7000-8000-000000000001");
        assertThatThrownBy(()->disabled.checkReference("esign-test:01991df1-1000-7000-8000-000000000001"))
                .hasMessage("TEST_SIGNING_DISABLED");
    }
}
