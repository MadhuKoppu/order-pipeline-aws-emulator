package com.madhukoppu.orderpipeline.infra;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * AWS SDK v2 clients.
 *
 * <p>Endpoint, region and credentials deliberately come from the SDK's default
 * providers, not from code. Locally, {@code scripts/emulator-env.sh} sets
 * AWS_ENDPOINT_URL, AWS_REGION and AWS_SHARED_CREDENTIALS_FILE; in production the
 * same code picks up the real endpoints, region and IAM role. So there is no
 * {@code endpointOverride(...)} here.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PipelineProperties.class)
public class AwsClientsConfig {

    private static final Logger log = LoggerFactory.getLogger(AwsClientsConfig.class);

    /**
     * One HTTP client shared by all three service clients. Shared clients are not
     * closed by the service clients, so Spring closes it on shutdown.
     *
     * <p>When {@code pipeline.aws.ssl-bundle} is set (only in the {@code emulator}
     * profile), the client trusts that bundle's certificates instead of the JVM
     * defaults. Scoping trust to this client, rather than setting the JVM-wide
     * javax.net.ssl.trustStore, means nothing else in the process trusts the
     * emulator's self-signed CA.
     */
    @Bean(destroyMethod = "close")
    SdkHttpClient awsHttpClient(PipelineProperties properties, SslBundles sslBundles) {
        ApacheHttpClient.Builder builder = ApacheHttpClient.builder();
        String bundleName = properties.aws().sslBundle();
        if (StringUtils.hasText(bundleName)) {
            var trustManagers = sslBundles.getBundle(bundleName).getManagers().getTrustManagers();
            builder.tlsTrustManagersProvider(() -> trustManagers);
            log.atInfo().setMessage("AWS HTTP client using SSL bundle for trust")
                    .addKeyValue("sslBundle", bundleName).log();
        }
        return builder.build();
    }

    @Bean(destroyMethod = "close")
    DynamoDbClient dynamoDbClient(SdkHttpClient awsHttpClient) {
        return DynamoDbClient.builder().httpClient(awsHttpClient).build();
    }

    @Bean(destroyMethod = "close")
    SqsClient sqsClient(SdkHttpClient awsHttpClient) {
        return SqsClient.builder().httpClient(awsHttpClient).build();
    }

    @Bean(destroyMethod = "close")
    S3Client s3Client(SdkHttpClient awsHttpClient) {
        return S3Client.builder().httpClient(awsHttpClient).build();
    }
}
