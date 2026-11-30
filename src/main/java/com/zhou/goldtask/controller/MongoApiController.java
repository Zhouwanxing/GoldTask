package com.zhou.goldtask.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.util.SaResult;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.mongodb.client.AggregateIterable;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.InsertManyResult;
import com.mongodb.client.result.UpdateResult;
import org.bson.Document;
import org.bson.json.JsonWriterSettings;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 通用 MongoDB HTTP 接口，供 wx_mac 之类的客户端经 HTTP 做库表浏览和增删查改。
 * 入参里的 filter / update / pipeline 都是 JSON（支持 $oid、$date 等 Extended JSON）。
 */
@RestController
@RequestMapping("/page/mongo")
@SaCheckLogin
@SaCheckRole("mongo")
public class MongoApiController {
    @Resource
    private MongoClient mongoClient;

    private static final Pattern NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_.\\-]{1,120}$");
    private static final int MAX_LIMIT = 1000;
    private static final int DEFAULT_LIMIT = 50;
    private static final JsonWriterSettings RELAXED = JsonWriterSettings.builder().build();

    @PostMapping("/databases")
    public SaResult databases() {
        List<String> names = new ArrayList<>();
        mongoClient.listDatabaseNames().into(names);
        return SaResult.data(names);
    }

    @PostMapping("/collections")
    public SaResult collections(@RequestBody JSONObject body) {
        String db = requireName(body, "db");
        List<String> names = new ArrayList<>();
        mongoClient.getDatabase(db).listCollectionNames().into(names);
        return SaResult.data(names);
    }

    /** 各集合的估算文档数，走元数据，不扫全表。 */
    @PostMapping("/counts")
    public SaResult counts(@RequestBody JSONObject body) {
        String db = requireName(body, "db");
        MongoDatabase database = mongoClient.getDatabase(db);
        JSONObject data = new JSONObject(true);
        for (String name : database.listCollectionNames()) {
            try {
                data.set(name, database.getCollection(name).estimatedDocumentCount());
            } catch (RuntimeException ignored) {
                // 视图等集合没有估算数时跳过，客户端只是不显示。
            }
        }
        return SaResult.data(data);
    }

    @PostMapping("/indexes")
    public SaResult indexes(@RequestBody JSONObject body) {
        MongoCollection<Document> collection = collectionOf(body);
        List<Document> specs = new ArrayList<>();
        collection.listIndexes().into(specs);
        JSONArray data = new JSONArray();
        for (Document spec : specs) {
            JSONObject item = new JSONObject(true);
            item.set("name", spec.getString("name"));
            Document key = spec.get("key", Document.class);
            item.set("key", key == null ? "" : keyText(key));
            item.set("unique", Boolean.TRUE.equals(spec.getBoolean("unique")));
            item.set("sparse", Boolean.TRUE.equals(spec.getBoolean("sparse")));
            Object ttl = spec.get("expireAfterSeconds");
            if (ttl instanceof Number) {
                item.set("ttl", ((Number) ttl).intValue());
            }
            data.add(item);
        }
        return SaResult.data(data);
    }

    /** find / aggregate 的 executionStats。返回的就是 explain 文档。 */
    @PostMapping("/explain")
    public SaResult explain(@RequestBody JSONObject body) {
        String db = requireName(body, "db");
        String collection = requireName(body, "collection");
        Document inner = new Document();
        if ("aggregate".equals(body.getStr("kind"))) {
            JSONArray pipelineArray = body.getJSONArray("pipeline");
            if (pipelineArray == null || pipelineArray.isEmpty()) {
                throw new IllegalArgumentException("pipeline 需要非空数组");
            }
            List<Document> pipeline = new ArrayList<>();
            for (Object item : pipelineArray) {
                Document stage = Document.parse(item.toString());
                String key = stage.keySet().stream().findFirst().orElse("");
                if ("$out".equals(key) || "$merge".equals(key)) {
                    throw new IllegalArgumentException("暂不支持 " + key);
                }
                pipeline.add(stage);
            }
            inner.append("aggregate", collection).append("pipeline", pipeline).append("cursor", new Document());
        } else {
            inner.append("find", collection);
            Document filter = parseDoc(body.getStr("filter"), "filter");
            rejectWhere(filter);
            if (filter != null) {
                inner.append("filter", filter);
            }
            Document projection = parseDoc(body.getStr("projection"), "projection");
            if (projection != null) {
                inner.append("projection", projection);
            }
            Document sort = parseDoc(body.getStr("sort"), "sort");
            if (sort != null) {
                inner.append("sort", sort);
            }
            Integer skip = body.getInt("skip");
            if (skip != null && skip > 0) {
                inner.append("skip", skip);
            }
            Integer limit = body.getInt("limit");
            if (limit != null && limit > 0) {
                inner.append("limit", Math.min(limit, MAX_LIMIT));
            }
        }
        Document command = new Document("explain", inner).append("verbosity", "executionStats");
        Document result = mongoClient.getDatabase(db).runCommand(command);
        return SaResult.data(JSONUtil.parseObj(result.toJson(RELAXED)));
    }

    @PostMapping("/find")
    public SaResult find(@RequestBody JSONObject body) {
        MongoCollection<Document> collection = collectionOf(body);
        Document filter = parseDoc(body.getStr("filter"), "filter");
        rejectWhere(filter);
        if (filter == null) {
            filter = new Document();
        }
        FindIterable<Document> iterable = collection.find(filter);
        Document projection = parseDoc(body.getStr("projection"), "projection");
        if (projection != null) {
            iterable.projection(projection);
        }
        Document sort = parseDoc(body.getStr("sort"), "sort");
        if (sort != null) {
            iterable.sort(sort);
        }
        Integer skip = body.getInt("skip");
        if (skip != null && skip > 0) {
            iterable.skip(skip);
        }
        int limit = clampLimit(body.getInt("limit"));
        iterable.limit(limit);
        List<Document> docs = iterable.into(new ArrayList<>());
        JSONObject data = new JSONObject();
        data.set("count", docs.size());
        data.set("limit", limit);
        data.set("docs", toJsonArray(docs));
        return SaResult.data(data);
    }

    @PostMapping("/aggregate")
    public SaResult aggregate(@RequestBody JSONObject body) {
        MongoCollection<Document> collection = collectionOf(body);
        JSONArray pipelineArray = body.getJSONArray("pipeline");
        if (pipelineArray == null || pipelineArray.isEmpty()) {
            throw new IllegalArgumentException("pipeline 需要非空数组");
        }
        List<Document> pipeline = new ArrayList<>();
        boolean hasLimit = false;
        for (Object item : pipelineArray) {
            Document stage = Document.parse(item.toString());
            String key = stage.keySet().stream().findFirst().orElse("");
            if ("$out".equals(key) || "$merge".equals(key)) {
                throw new IllegalArgumentException("暂不支持 " + key);
            }
            if ("$limit".equals(key)) {
                hasLimit = true;
            }
            pipeline.add(stage);
        }
        if (!hasLimit) {
            pipeline.add(new Document("$limit", MAX_LIMIT + 1));
        }
        AggregateIterable<Document> iterable = collection.aggregate(pipeline);
        List<Document> docs = new ArrayList<>();
        boolean truncated = false;
        for (Document doc : iterable) {
            if (docs.size() == MAX_LIMIT) {
                truncated = true;
                break;
            }
            docs.add(doc);
        }
        JSONObject data = new JSONObject();
        data.set("count", docs.size());
        data.set("truncated", truncated);
        data.set("docs", toJsonArray(docs));
        return SaResult.data(data);
    }

    @PostMapping("/insert")
    public SaResult insert(@RequestBody JSONObject body) {
        MongoCollection<Document> collection = collectionOf(body);
        JSONArray documents = body.getJSONArray("documents");
        if (documents == null || documents.isEmpty()) {
            throw new IllegalArgumentException("documents 需要非空数组");
        }
        List<Document> docs = new ArrayList<>();
        for (Object item : documents) {
            docs.add(Document.parse(item.toString()));
        }
        JSONObject data = new JSONObject();
        if (docs.size() == 1) {
            collection.insertOne(docs.get(0));
            data.set("inserted", 1);
        } else {
            InsertManyResult result = collection.insertMany(docs);
            data.set("inserted", result.getInsertedIds().size());
        }
        return SaResult.data(data);
    }

    @PostMapping("/update")
    public SaResult update(@RequestBody JSONObject body) {
        MongoCollection<Document> collection = collectionOf(body);
        Document filter = requireDoc(body.getStr("filter"), "filter");
        rejectWhere(filter);
        Document update = requireDoc(body.getStr("update"), "update");
        boolean many = Boolean.TRUE.equals(body.getBool("many"));
        boolean upsert = Boolean.TRUE.equals(body.getBool("upsert"));
        requireConfirmIfEmpty(body, filter);
        UpdateResult result;
        if (many) {
            if (upsert) {
                throw new IllegalArgumentException("updateMany 暂不支持 upsert");
            }
            result = collection.updateMany(filter, update);
        } else {
            result = collection.updateOne(filter, update, new UpdateOptions().upsert(upsert));
        }
        JSONObject data = new JSONObject();
        data.set("matched", result.getMatchedCount());
        data.set("modified", result.getModifiedCount());
        data.set("upserted", result.getUpsertedId() == null ? 0 : 1);
        return SaResult.data(data);
    }

    /**
     * 整篇替换一条文档（Robo 3T 的 Edit Document）。
     * updateOne 只接受 $set 这类操作符，替换必须走 replaceOne。
     */
    @PostMapping("/replace")
    public SaResult replace(@RequestBody JSONObject body) {
        MongoCollection<Document> collection = collectionOf(body);
        Document filter = requireDoc(body.getStr("filter"), "filter");
        rejectWhere(filter);
        if (filter.isEmpty()) {
            throw new IllegalArgumentException("替换需要 _id 条件");
        }
        Document replacement = requireDoc(body.getStr("replacement"), "replacement");
        UpdateResult result = collection.replaceOne(filter, replacement);
        if (result.getMatchedCount() == 0) {
            throw new IllegalArgumentException("没有匹配到文档，可能已被删除");
        }
        JSONObject data = new JSONObject();
        data.set("matched", result.getMatchedCount());
        data.set("modified", result.getModifiedCount());
        return SaResult.data(data);
    }

    @PostMapping("/delete")
    public SaResult delete(@RequestBody JSONObject body) {
        MongoCollection<Document> collection = collectionOf(body);
        Document filter = requireDoc(body.getStr("filter"), "filter");
        rejectWhere(filter);
        boolean many = Boolean.TRUE.equals(body.getBool("many"));
        requireConfirmIfEmpty(body, filter);
        DeleteResult result = many ? collection.deleteMany(filter) : collection.deleteOne(filter);
        JSONObject data = new JSONObject();
        data.set("deleted", result.getDeletedCount());
        return SaResult.data(data);
    }

    private MongoCollection<Document> collectionOf(JSONObject body) {
        String db = requireName(body, "db");
        String collection = requireName(body, "collection");
        MongoDatabase database = mongoClient.getDatabase(db);
        return database.getCollection(collection);
    }

    private String requireName(JSONObject body, String key) {
        String value = body.getStr(key);
        if (value == null || !NAME_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException(key + " 不合法：" + value);
        }
        return value;
    }

    private Document parseDoc(String json, String field) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            return Document.parse(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(field + " 不是合法 JSON：" + e.getMessage());
        }
    }

    private Document requireDoc(String json, String field) {
        Document doc = parseDoc(json, field);
        if (doc == null) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return doc;
    }

    private void rejectWhere(Document doc) {
        if (doc != null && doc.toJson().contains("$where")) {
            throw new IllegalArgumentException("暂不支持 $where");
        }
    }

    private void requireConfirmIfEmpty(JSONObject body, Document filter) {
        if (filter.isEmpty() && !Boolean.TRUE.equals(body.getBool("confirm"))) {
            throw new IllegalArgumentException("条件为空会影响全部文档，请带 confirm: true 重新执行");
        }
    }

    private String keyText(Document key) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, Object> entry : key.entrySet()) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(entry.getKey()).append(": ").append(entry.getValue());
        }
        return builder.toString();
    }

    private int clampLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private JSONArray toJsonArray(List<Document> docs) {
        JSONArray array = new JSONArray();
        for (Document doc : docs) {
            array.add(JSONUtil.parseObj(doc.toJson(RELAXED)));
        }
        return array;
    }
}
