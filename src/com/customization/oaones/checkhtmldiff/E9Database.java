package com.customization.oaones.checkhtmldiff;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;

enum E9Database {
    SQL_SERVER, MYSQL, ORACLE;

    static E9Database detect(Connection connection) throws SQLException {
        return from(connection.getMetaData().getDatabaseProductName());
    }

    static E9Database from(String name) {
        String type = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case "sqlserver":
            case "sql server":
            case "microsoft sql server":
            case "mssql":
                return SQL_SERVER;
            case "mysql":
                return MYSQL;
            case "oracle":
                return ORACLE;
            default:
                throw new IllegalStateException("不支持的 E9 数据库类型：" + name);
        }
    }

    String table(String name) {
        if (this != SQL_SERVER) return name;
        switch (name) {
            case "workflow_datainput_entry": return "Workflow_DataInput_entry";
            case "workflow_datainput_field": return "Workflow_DataInput_field";
            case "workflow_datainput_main": return "Workflow_DataInput_main";
            case "workflow_datainput_table": return "Workflow_DataInput_table";
            case "workflow_nodeformgroup": return "workflow_NodeFormGroup";
            case "workflow_selectitem": return "workflow_SelectItem";
            case "workflow_versionnoderelation": return "workflow_versionNodeRelation";
            default: return name;
        }
    }

    // sql 是带 ORDER BY 的查询，Oracle 需先排序再筛选 ROWNUM。
    String firstRow(String sql) {
        switch (this) {
            case SQL_SERVER: return "select top 1 " + sql.substring("select ".length());
            case MYSQL: return sql + " limit 1";
            case ORACLE: return "select * from (" + sql + ") where rownum=1";
            default: throw new AssertionError(this);
        }
    }

    String quoteMarginColumn(String name) {
        switch (this) {
            case SQL_SERVER: return "[" + name + "]";
            case MYSQL: return "`" + name + "`";
            case ORACLE: return "\"" + name.toUpperCase(Locale.ROOT) + "\"";
            default: throw new AssertionError(this);
        }
    }
}
