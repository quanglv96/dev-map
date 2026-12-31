package com.devmap.agent;

import java.util.function.Consumer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/** SD-21: the agent of a trial build unless the PMO asked for the real one. Costs nothing and changes nothing. */
@Component
@Primary
@ConditionalOnProperty(name = "devmap.trial.agent", havingValue = "fake")
public class TrialProvider implements AgentProvider {

  @Override
  public Result run(Call call, Consumer<Event> sink) {
    sink.accept(new Event("text", "Agent giả lập của bản thử"));
    return new Result(true, "(Bản thử) Agent giả lập: không đọc code, không sửa gì, không tốn token.", Usage.ZERO);
  }
}
