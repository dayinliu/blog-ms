package com.blog.interaction.dm.config;

import com.blog.contract.feign.MediaPrivateClient;
import com.blog.contract.feign.UserClient;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Target;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证内部服务令牌仅注入到 MediaPrivateClient，不泄漏至其他 Feign 客户端。 */
class DmInternalFeignConfigTest {

    @Test
    void interceptorAttachesTokenOnlyToMediaPrivateClient() {
        DmInternalFeignConfig config = new DmInternalFeignConfig();
        RequestInterceptor interceptor = config.mediaPrivateInternalTokenInterceptor("tok-secret-123");

        RequestTemplate mediaReq = new RequestTemplate();
        mediaReq.feignTarget(new Target.HardCodedTarget<>(MediaPrivateClient.class, "media-service", "http://media-service"));
        interceptor.apply(mediaReq);
        assertThat(mediaReq.headers().get(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER))
                .containsExactly("tok-secret-123");

        RequestTemplate userReq = new RequestTemplate();
        userReq.feignTarget(new Target.HardCodedTarget<>(UserClient.class, "user-service", "http://user-service"));
        interceptor.apply(userReq);
        assertThat(userReq.headers()).doesNotContainKey(MediaPrivateClient.INTERNAL_SERVICE_TOKEN_HEADER);
    }
}
