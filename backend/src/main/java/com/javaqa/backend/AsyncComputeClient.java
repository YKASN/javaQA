package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;

@Component
class AsyncComputeClient {
    final AsyncSettings s;final Json json;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    AsyncComputeClient(AsyncSettings s,Json json){this.s=s;this.json=json;}
    JsonNode call(AsyncJobs.Claim c,String path,byte[] body,String filename,String mime){
        long remaining=Math.min(c.kind().equals("KB")?900000:300000,c.deadline()-Json.now());
        if(remaining<=0)throw new ApiException(409,"job_deadline_exceeded");
        try{
            var request=HttpRequest.newBuilder(URI.create(s.computeUrl.replaceAll("/$","")+path)).timeout(Duration.ofMillis(remaining))
                .header("Authorization","Bearer "+s.computeToken).header("X-Job-ID",c.id()).header("X-Job-Token",c.token())
                .header("X-Job-Fence",Long.toString(c.fence())).header("X-Job-Deadline",Long.toString(Math.min(c.deadline(),Json.now()+remaining)))
                .header("Content-Type",mime);
            if(filename!=null)request.header("X-Filename-B64",java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(filename.getBytes(StandardCharsets.UTF_8)));
            var response=client.send(request.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),HttpResponse.BodyHandlers.ofInputStream());
            try(var input=response.body()){
                java.util.concurrent.CompletableFuture.delayedExecutor(Math.max(1,Math.min(c.deadline()-Json.now(),remaining)),java.util.concurrent.TimeUnit.MILLISECONDS).execute(()->{try{input.close();}catch(java.io.IOException ignored){}});
                if(response.statusCode()!=200)throw new ApiException(java.util.Set.of(400,403,409,413,422).contains(response.statusCode())?422:503,"async_compute_rejected");
                byte[] result=input.readNBytes(64*1024*1024+1);if(result.length>64*1024*1024)throw new ApiException(422,"async_result_too_large");
                return json.read(new String(result,StandardCharsets.UTF_8));
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"async_compute_interrupted");}
        catch(java.io.IOException e){throw new ApiException(503,"async_compute_unavailable");}
    }
}
