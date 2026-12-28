package gg.auroramc.aurora.internal.config;

import lombok.Getter;

import java.util.List;

@Getter
public class NovaProfilConfig {
    private Boolean enabled = true;
    private List<String> sharedData = List.of("aurora/localization");
    private Boolean deleteDataWithProfile = false;
}
