package com.hp.aliopt;

import net.neoforged.fml.loading.FMLLoader;

/** 只读取加载器元数据，避免在 Mixin 筛选时提前加载游戏类。 */
public final class AliGeneration {
    private static final int VERSION = version("ali");
    private static final int CORE_VERSION = version("aci");
    public static final boolean VARIABLE_PRECISION = CORE_VERSION >= 1007;
    public static final boolean MODERN = VERSION >= 3000;
    public static final boolean SUPPORTED = VERSION >= 2006 && CORE_VERSION >= (MODERN ? 1007 : 1006);

    private AliGeneration() {
    }

    private static int version(String id) {
        var loader = FMLLoader.getCurrentOrNull();
        var list = loader == null ? null : loader.getLoadingModList();
        if (list != null) {
            for (var mod : list.getMods()) {
                if (id.equals(mod.getModId())) {
                    var v = mod.getVersion();
                    return v.getMajorVersion() * 1000 + v.getMinorVersion();
                }
            }
        }
        return 0;
    }
}
