
package com.queuepilot.handler;

import com.queuepilot.entity.Job;

import java.util.Map;

public interface JobHandler {

    String getJobType();

    Map<String, Object> execute(Job job) throws Exception;
}
