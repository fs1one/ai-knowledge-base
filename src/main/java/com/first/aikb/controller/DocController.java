package com.first.aikb.controller;

import com.first.aikb.common.Result;
import com.first.aikb.entity.Chunk;
import com.first.aikb.entity.Doc;
import com.first.aikb.service.DocService;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/doc")
@RequiredArgsConstructor
public class DocController {

    private final DocService docService;
    private final com.first.aikb.search.DocVisibilityService visibilityService;

    @PostMapping("/upload")
    public Result<Long> upload(@RequestParam("file")MultipartFile file){
        return Result.ok(docService.upload(file));
    }

    public record VisibilityRequest(String visibility, Long teamId) {}

    @PutMapping("/{id}/visibility")
    public Result<String> setVisibility(@PathVariable("id") long docId,
            @RequestBody VisibilityRequest request) {
        visibilityService.update(docId, request.visibility(), request.teamId());
        return Result.ok("ok");
    }

    @PostMapping("/{id}/replace")
    public Result<DocService.ReplacementResult> replace(@PathVariable("id") Long id,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "strategy", defaultValue = "paragraph") String strategy) {
        return Result.ok(docService.replace(id, file, strategy));
    }

    // 路径里的变量名必须和 @PathVariable 的 name 完全一致，否则 Spring 找不到 'id' 会抛 MissingPathVariableException
    @GetMapping
    public Result<List<Doc>> list() {
        return Result.ok(docService.list());
    }

    @GetMapping("/{id}/chunks")
    public Result<List<Chunk>> chunks(@PathVariable("id") Long id,
                                      @RequestParam(value = "strategy", required = false) String strategy) {
        return Result.ok(docService.chunks(id, strategy));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable("id") Long id) {
        docService.delete(id);
        return Result.ok(null);
    }

    @PostMapping("/{id}/parse")
    public Result<Integer> parse(@PathVariable("id") Long id,
                                 @RequestParam(value = "strategy", required = false, defaultValue =
                                         "paragraph") String strategy){
        return Result.ok(docService.parse(id, strategy));
    }
}
