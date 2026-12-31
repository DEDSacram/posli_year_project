package cz.bazar.controller;

import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.UserDtos.FavoriteIdsResponse;
import cz.bazar.dto.UserDtos.FavoriteResponse;
import cz.bazar.service.FavoriteService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/favorites")
public class FavoriteController {
  private final FavoriteService favorites;
  public FavoriteController(FavoriteService favorites) { this.favorites = favorites; }

  @GetMapping("/ids")
  public FavoriteIdsResponse ids() {
    return new FavoriteIdsResponse(favorites.ids());
  }

  @GetMapping("/mine")
  public Page<Object> mine() {
    return new Page<>(favorites.mine(), null);
  }

  @PostMapping("/{listingId}")
  public ResponseEntity<FavoriteResponse> add(@PathVariable Long listingId) {
    return ResponseEntity.status(201).body(favorites.add(listingId));
  }

  @DeleteMapping("/{listingId}")
  public FavoriteResponse remove(@PathVariable Long listingId) {
    return favorites.remove(listingId);
  }
}
