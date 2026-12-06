package com.madhukoppu.orderpipeline.infra;

import com.madhukoppu.orderpipeline.consumer.Receipt;
import com.madhukoppu.orderpipeline.consumer.ReceiptStore;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import tools.jackson.databind.json.JsonMapper;

@Component
class S3ReceiptStore implements ReceiptStore {

    private final S3Client s3;
    private final JsonMapper json;
    private final String bucket;

    S3ReceiptStore(S3Client s3, JsonMapper json, PipelineProperties properties) {
        this.s3 = s3;
        this.json = json;
        this.bucket = properties.receiptsBucket();
    }

    @Override
    public void write(Receipt receipt) {
        s3.putObject(r -> r.bucket(bucket)
                        .key(Receipt.keyFor(receipt.orderId()))
                        .contentType("application/json"),
                RequestBody.fromBytes(json.writeValueAsBytes(receipt)));
    }
}
