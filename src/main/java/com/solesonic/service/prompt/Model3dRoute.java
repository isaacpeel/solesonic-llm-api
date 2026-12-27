package com.solesonic.service.prompt;

import com.solesonic.config.a2a.A2AAgentRegistry;
import com.solesonic.service.decision.DecisionModel;
import org.apache.commons.lang3.StringUtils;
import org.springaicommunity.typesafe.question.Noul;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Whether a plain chat message asks to make something with a 3D printer. Such a message goes to the 3D printing expert,
 * which works out with the user what to make, a question at a time, and orders the model once they approve it
 * (A2AHandoffService). A request that is already complete goes there too, and gets the approval card at once: the decision
 * model can't tell the two apart.
 * <p>
 * On 55 labelled messages (2026-12-27) kev rated the 23 such requests 0.50 to 0.93 and 30 of the 32 others 0.46 or less;
 * the two above were how to export an STL from a CAD program, and a change to something made earlier.
 * <p>
 * Blocking; call it inside the turn's credential scope, which carries the user's key. No answer is no route, and
 * while the agent isn't registered the decision model isn't asked.
 */
@Service
public class Model3dRoute {

    static final Noul MODEL_3D_REQUEST = Noul.builder()
            .instructions("Is the user asking for help to make something with a 3D printer: a 3D model, an STL, or an object "
                    + "to print?")
            .whenTrue("a request to create, design, build or work out a 3D model, an STL or CAD file, or an object to 3D print, "
                    + "such as 'help me create a 3D model', 'I want to build an STL', 'can you design a bracket I can print' or "
                    + "'I need a replacement knob, can we print one'")
            .whenFalse("anything else, such as a question about 3D printers, filament, slicer settings or how to use a CAD "
                    + "program or fix its code, a request for a picture, a video, a chart or code, a data or machine learning "
                    + "model, or making something without a 3D printer")
            .build();

    private final DecisionModel decisionModel;
    private final A2AAgentRegistry agentRegistry;
    private final double threshold;
    private final String agentName;

    public Model3dRoute(DecisionModel decisionModel,
                        A2AAgentRegistry agentRegistry,
                        @Value("${solesonic.decision.model3d-route-threshold}") double threshold,
                        @Value("${solesonic.model3d-agent.name}") String agentName) {
        this.decisionModel = decisionModel;
        this.agentRegistry = agentRegistry;
        this.threshold = threshold;
        this.agentName = agentName;
    }

    /**
     * The registered name of the agent such a message goes to.
     */
    public String agentName() {
        return agentName;
    }

    public boolean applies(String message) {
        if (StringUtils.isBlank(message) || agentRegistry.agent(agentName).isEmpty()) {
            return false;
        }

        return decisionModel.probability("3d model route", Map.of("message", message), MODEL_3D_REQUEST).orElse(0.0) >= threshold;
    }
}
