package dev.jdguo.bank.ledger;

/** Central administration channels. Buybacks currently retire treasury notes only. */
public enum CentralChannel {
    FISCAL_INFRA("财政基建拨款"),
    OMO_BUYBACK("公开市场回购"),
    FX_DEFEND_SELL("护盘调储备"),
    TAX_SURPLUS_BURN("税收盈余销毁");

    private final String label;

    CentralChannel(String label) { this.label = label; }

    public String label() { return label; }
}
