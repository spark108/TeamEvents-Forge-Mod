package ru.spark108.teamevents.game;

import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class GatewaySupportTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void rewardTemplateTreatsUserInputAsOneArgument() {
        String template = "/economy add {player} {amount} {team_name}";
        RewardDelivery.validateTemplate(template);
        Map<String, String> values = new HashMap<>();
        values.put("player", "Steve");
        values.put("amount", "500");
        values.put("team_name", "@a ; op Evil\n/stop");

        assertArrayEquals(new String[]{"economy", "add", "Steve", "500", "_a___op_Evil__stop"},
                RewardDelivery.render(template, values).split(" "));
    }

    @Test
    public void rewardCommandNameCannotBeSuppliedByAPlaceholder() {
        try {
            RewardDelivery.validateTemplate("{team_name} give {player}");
            fail("Dynamic command name was accepted");
        } catch (GameValues.Failure expected) {
            assertEquals("invalid_command", expected.code);
        }
    }

    @Test
    public void bundledExampleCanBeReadAndExported() throws Exception {
        Path directory = folder.getRoot().toPath();
        Files.copy(Paths.get("examples", "morzh.json"), directory.resolve("morzh.json"));
        ChallengeFiles files = new ChallengeFiles(directory);

        JsonObject challenge = files.read("morzh");
        assertEquals("Морж", challenge.get("title").getAsString());
        assertEquals(10, challenge.get("places").getAsInt());
        assertEquals("LEADER_SELECTED", challenge.get("submitter").getAsString());
        assertEquals(3, challenge.getAsJsonArray("rewards").size());

        files.write("morzh", challenge);
        assertEquals(challenge, files.read("morzh"));
    }
}
